package com.projectx.script

import com.projectx.script.Script.Companion.INTERRUPT_POLL_MILLIS
import com.projectx.script.Script.Companion.TICK_MILLIS
import com.projectx.script.api.localPlayer
import com.projectx.util.gaussian
import com.projectx.webwalker.WebWalker
import world.gregs.voidps.type.Tile

/**
 * Carries out a [Wait] for [script] on its coroutine: what a [JavaScript]'s `onLoop` returns, and what a
 * [BlockingScript] hands to `await`. [interruptCheck] is asked while it waits; once it says yes the wait ends.
 */
internal class WaitPerformer(
    private val script: Script,
    private val interruptCheck: () -> Boolean,
    private val beforeEachStep: () -> Unit,
) {
    var interrupted = false
        private set

    fun reset() {
        interrupted = false
    }

    private fun interruptRequested(): Boolean {
        if (!interrupted) interrupted = runCatching { interruptCheck() }.getOrDefault(false)
        return interrupted
    }

    /** Performs [wait]; false once a [Wait.abort] or the interrupt check has ended the steps it was part of. */
    suspend fun perform(wait: Wait?): Boolean {
        when (wait) {
            null -> Unit
            Wait.Abort -> return false
            is Wait.Guarded -> {
                val finished = script.interruptWhen({ runCatching { wait.condition.asBoolean }.getOrDefault(false) }, INTERRUPT_POLL_MILLIS) {
                    perform(wait.wait)
                }
                if (finished == null) {
                    wait.onInterrupted?.run()
                    return !interrupted
                }
                return finished
            }
            is Wait.Millis -> {
                val millis = if (wait.variance == 0) wait.mean else gaussian(wait.mean, wait.variance)
                val until = System.currentTimeMillis() + millis
                script.delayUntil(millis.toLong().coerceAtLeast(0), INTERRUPT_POLL_MILLIS) {
                    System.currentTimeMillis() >= until || interruptRequested()
                }
            }
            is Wait.Until -> script.delayUntil(wait.timeoutMillis, wait.pollMillis.coerceAtMost(INTERRUPT_POLL_MILLIS)) {
                wait.predicate.asBoolean || interruptRequested()
            }
            is Wait.While -> script.delayUntil(wait.timeoutMillis, INTERRUPT_POLL_MILLIS) {
                !wait.predicate.asBoolean || interruptRequested()
            }
            is Wait.XpDrop -> script.waitForXPDrop(wait.skill, wait.timeoutMillis)
            is Wait.Idle -> {
                var idleChecks = 0
                var nextCheck = System.currentTimeMillis() + TICK_MILLIS
                script.delayUntil(wait.maxTicks.toLong() * TICK_MILLIS, INTERRUPT_POLL_MILLIS) {
                    if (System.currentTimeMillis() >= nextCheck) {
                        nextCheck += TICK_MILLIS
                        val busy = localPlayer.isMoving || (wait.countAnimation && localPlayer.isAnimating)
                        idleChecks = if (busy) 0 else idleChecks + 1
                    }
                    idleChecks >= wait.idleChecks || interruptRequested()
                }
            }
            is Wait.Sequence -> for (step in wait.steps) {
                if (script.stopped) return true
                if (interruptRequested()) return false
                beforeEachStep()
                if (!perform(step.run())) return false
            }
            is Wait.Loop -> while (!script.stopped) {
                if (interruptRequested()) return false
                beforeEachStep()
                val next = wait.step.run() ?: break
                if (!perform(next)) return false
            }
            is Wait.WebWalk -> {
                val result = WebWalker.walk(script, Tile.of(wait.x, wait.y, wait.plane), wait.arriveDistance, wait.useLodestones)
                wait.onResult?.accept(result)
            }
            is Wait.Call<*> -> performCall(wait)
        }
        return !interrupted
    }

    private suspend fun <T> performCall(wait: Wait.Call<T>) {
        // Boxed so a helper that legitimately returns null is not mistaken for an interrupted one.
        val outcome = script.interruptWhen({ interruptRequested() }) { Outcome(wait.action(script)) } ?: return
        wait.onResult?.accept(outcome.value)
    }

    private class Outcome<T>(val value: T)
}
