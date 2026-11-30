package com.projectx.script


/**
 * Base class for scripts written in Java.
 *
 * Script bodies run on the client's main-logic tick, so a Java script must never block —
 * a `Thread.sleep` here would freeze the game, and Java cannot implement Kotlin's suspending
 * [Script.loop] correctly (the continuation it receives cannot be honoured, so every wait
 * would silently return immediately and the loop would spin at tick rate).
 *
 * [onLoop] therefore returns the [Wait] the engine should perform on the script's behalf,
 * and the engine does the suspending. Outcome-gated waits stay available: see [Wait.until].
 * Every Kotlin helper that waits has a [Wait] of the same name, so nothing in the API is Kotlin-only.
 */
abstract class JavaScript : Script() {

    /** One pass of the script. Return what the engine should wait for before the next pass. */
    abstract fun onLoop(): Wait

    /**
     * Called before every step of a [Wait.sequence] or [Wait.loop] runs. A step can start long after
     * [onLoop] returned, so refresh anything the steps read from the game here.
     */
    protected open fun beforeEachStep() {}

    /**
     * Checked about every [INTERRUPT_POLL_MILLIS] ms while a wait runs, and before every step. Returning true abandons
     * the current wait and every sequence and loop around it, and [onLoop] runs straight away. See [Script.shouldInterrupt].
     *
     * Redeclared here because scripts compiled against older APIs found it on this class.
     */
    override fun shouldInterrupt(): Boolean = false

    private val performer = WaitPerformer(this, { shouldInterrupt() }, { beforeEachStep() })

    final override suspend fun loop() {
        performer.reset()
        performer.perform(onLoop())
    }

    companion object {
        const val INTERRUPT_POLL_MILLIS = Script.INTERRUPT_POLL_MILLIS
    }
}

/** One step of a [Wait.sequence]: act, then return what to wait for before the next step, or null for nothing. */
fun interface Step {
    fun run(): Wait?
}
