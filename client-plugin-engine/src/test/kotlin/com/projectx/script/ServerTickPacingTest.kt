package com.projectx.script

import com.projectx.script.api.ServerTick
import kotlinx.coroutines.delay
import kotlin.coroutines.Continuation
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerTickPacingTest {

    @Test
    fun `a wait that ends carries on in the same frame`() {
        val dispatcher = ClientPulseDispatcher()
        var resumed = false
        val body: suspend () -> Unit = {
            delay(1)
            resumed = true
        }
        body.startCoroutine(Continuation(dispatcher) { it.getOrThrow() })
        dispatcher.tick()
        Thread.sleep(5)
        dispatcher.tick()
        assertTrue(resumed)
    }

    private class TickPaced : Script() {
        var passes = 0
        var tickHooks = 0

        override fun onStart() = setLoopOnServerTick()

        override fun onTickLoop() {
            tickHooks++
        }

        override suspend fun loop() {
            passes++
        }
    }

    @Test
    fun `a tick-paced pass and the tick hook both run on the first frame after the tick`() {
        val script = TickPaced()
        script.tick()
        script.tick()
        assertEquals(1, script.passes)
        repeat(3) {
            Thread.sleep(3)
            script.tick()
        }
        assertEquals(1, script.passes, "no tick, no pass")
        val hooksBefore = script.tickHooks

        ServerTick.onTickEnd()
        Thread.sleep(3)
        script.tick()

        assertEquals(2, script.passes)
        assertEquals(hooksBefore + 1, script.tickHooks)
    }
}
