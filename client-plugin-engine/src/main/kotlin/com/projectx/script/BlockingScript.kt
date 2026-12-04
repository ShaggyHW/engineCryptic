package com.projectx.script

import com.projectx.util.gaussian
import java.util.function.BooleanSupplier
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine

/**
 * Base class for scripts written the blocking way: [onLoop] runs again and again, and
 * [sleep] and [sleepUntil] simply pause it, in Java or Kotlin alike. The body still runs on the game thread, paused at
 * each sleep and picked up on a later tick, so it reads the game and acts with none of the races a thread of its own
 * would have, and the game never waits on it. Sleep only from [onLoop] and what it calls, never while holding a lock.
 * A stopped script is simply not resumed. Passes are paced like any script's: [setLoop] and [setLoopOnServerTick]
 * set the pause between them. Needs a client started by launcher 1.43.0 or newer.
 */
abstract class BlockingScript : Script() {

    /** One pass of the script, free to block on [sleep] and [sleepUntil]. */
    abstract fun onLoop()

    private var fiber: Fiber? = null
    private var passEnded = false
    private var wakeAt = 0L
    private var scriptContext: CoroutineContext? = null
    private val performer = WaitPerformer(this, { stopped }, {})

    /** Pauses this script for [millis] ms while the game carries on. */
    fun sleep(millis: Long) {
        if (stopped) throw ScriptStoppedException()
        wakeAt = System.currentTimeMillis() + millis.coerceAtLeast(0)
        Fiber.yieldCurrent()
        if (stopped) throw ScriptStoppedException()
    }

    /** Pauses for a gaussian-random time around [mean] ms. */
    fun sleep(mean: Int, variance: Int) = sleep(gaussian(mean, variance).toLong().coerceAtLeast(0))

    /** Pauses until [condition] holds, checking about every tick slice; false when [timeoutMillis] ran out first. */
    fun sleepUntil(timeoutMillis: Long, condition: BooleanSupplier): Boolean {
        val end = System.currentTimeMillis() + timeoutMillis
        while (true) {
            if (condition.asBoolean) return true
            if (System.currentTimeMillis() >= end) return false
            sleep(SLEEP_UNTIL_POLL_MILLIS)
        }
    }

    /**
     * Carries out [wait] - any `Wait` helper, such as `Wait.webWalk` or `Wait.openNearestBank` - and returns once it
     * is done, pausing this script meanwhile. False when it was cut short. The way a Java port walks, banks and uses
     * every other API call that waits.
     */
    fun await(wait: Wait): Boolean = awaitSuspend { performer.reset(); performer.perform(wait) }

    /** Runs [block], which may call any suspending API helper such as `webWalk`, and returns its result once done. */
    @JvmSynthetic
    fun <T> awaitSuspend(block: suspend Script.() -> T): T {
        val context = scriptContext ?: error("awaitSuspend can only be called from onLoop")
        var outcome: Result<T>? = null
        block.startCoroutine(this, Continuation(context) { outcome = it })
        while (outcome == null) sleep(AWAIT_POLL_MILLIS)
        return outcome!!.getOrThrow()
    }

    final override suspend fun loop() {
        scriptContext = coroutineContext
        if (!Fiber.available) {
            println("[${javaClass.simpleName}] blocking scripts need the latest launcher; update it and restart the client.")
            stop()
            return
        }
        val fiber = fiber ?: Fiber { runBody() }.also { fiber = it }
        passEnded = false
        while (!fiber.done) {
            if (stopped) wakeAt = 0L
            suspendCancellableCoroutine { resumed -> BlockingFibers.schedule { fiber.resume(); resumed.resume(Unit) } }
            fiber.failure?.let { failure ->
                if (failure !is ScriptStoppedException) {
                    failure.printStackTrace()
                    stop()
                }
                return
            }
            if (passEnded) return
            if (stopped && fiber.done) return
            val wait = wakeAt - System.currentTimeMillis()
            if (wait > 0) delay(wait.toInt().coerceAtLeast(1))
        }
    }

    // Parks between passes, where none of the script's own frames are open, so the script's loop paces the next one.
    private fun runBody() {
        while (!stopped) {
            onLoop()
            passEnded = true
            Fiber.yieldCurrent()
        }
    }

    private companion object {
        const val SLEEP_UNTIL_POLL_MILLIS = 50L
        const val AWAIT_POLL_MILLIS = 20L
    }
}

/**
 * Steps [BlockingScript] bodies on the game thread once it has let go of the engine lock. Scripts tick while that lock
 * is held, and a continuation paused then takes the lock's ownership with it, leaving the game thread waiting on
 * itself: the client freezes. Bodies are queued from the tick and stepped by [runPending] after the lock is released.
 */
internal object BlockingFibers {
    private val pending = ArrayDeque<() -> Unit>()

    fun schedule(step: () -> Unit) {
        pending.addLast(step)
    }

    /** Game thread, with no lock held: runs each queued body until it next sleeps. */
    fun runPending() {
        while (pending.isNotEmpty()) pending.removeFirst()()
    }

    fun clear() = pending.clear()
}

/** Thrown from a [BlockingScript]'s sleep once the script is stopped, to unwind its body; it is not an error. */
class ScriptStoppedException : RuntimeException("script stopped")
