package com.projectx.script

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Timeout(15)
class BlockingScriptTest {
    @AfterTest
    fun dropLeftoverSteps() = BlockingFibers.clear()

    private class Untouched : BlockingScript() {
        var passes = 0

        override fun onLoop() {
            passes++
            sleep(5)
        }
    }

    @Test
    fun `a blocking script's body only runs from the step taken outside the engine lock`() {
        val script = Untouched()
        runBlocking {
            val ticking = launch { script.loop() }
            repeat(20) { yield() }
            assertEquals(0, script.passes, "the tick only queues the body, it never runs it")
            BlockingFibers.runPending()
            assertEquals(1, script.passes)
            ticking.cancel()
        }
    }

    @Test
    fun `a fiber runs on the calling thread and picks up where it paused`() {
        val steps = mutableListOf<String>()
        val caller = Thread.currentThread()
        var ranOn: Thread? = null
        val fiber = Fiber {
            ranOn = Thread.currentThread()
            steps += "first"
            Fiber.yieldCurrent()
            steps += "second"
        }
        fiber.resume()
        assertEquals(listOf("first"), steps)
        assertFalse(fiber.done)
        fiber.resume()
        assertEquals(listOf("first", "second"), steps)
        assertTrue(fiber.done)
        assertSame(caller, ranOn)
    }

    @Test
    fun `a throw from a fiber's body is kept, not passed to the caller`() {
        val fiber = Fiber { error("boom") }
        fiber.resume()
        assertTrue(fiber.done)
        assertEquals("boom", fiber.failure?.message)
    }

    private class Counter : BlockingScript() {
        var passes = 0
        var waited = false

        override fun onLoop() {
            passes++
            if (passes == 1) waited = sleepUntil(5000) { passes >= 1 }
            sleep(5)
            if (passes >= 3) stop()
        }
    }

    @Test
    fun `a blocking script loops, sleeps and ends when stopped`() {
        val script = Counter()
        runStepping { while (!script.stopped) script.loop() }
        assertEquals(3, script.passes)
        assertTrue(script.waited)
        assertTrue(script.stopped)
    }

    @Test
    fun `each loop call runs one pass, so the script's own pace sets the gap between passes`() {
        val script = Untouched()
        runStepping { script.loop() }
        assertEquals(1, script.passes)
        assertFalse(script.stopped)
        runStepping { script.loop() }
        assertEquals(2, script.passes)
    }

    private class Awaiter : BlockingScript() {
        var got: Int? = null
        var finished: Boolean? = null

        override fun onLoop() {
            got = awaitSuspend {
                delay(10)
                42
            }
            finished = await(Wait.ms(5))
            stop()
        }
    }

    @Test
    fun `a blocking script can run suspending helpers and Waits and get their result`() {
        val script = Awaiter()
        runStepping { script.loop() }
        assertEquals(42, script.got)
        assertEquals(true, script.finished)
    }

    private class Timeout : BlockingScript() {
        var result: Boolean? = null

        override fun onLoop() {
            result = sleepUntil(60) { false }
            stop()
        }
    }

    @Test
    fun `sleepUntil gives up when its condition never holds`() {
        val script = Timeout()
        runStepping { script.loop() }
        assertEquals(false, script.result)
    }

    // Plays the main loop: ticks run the script's coroutine, and between ticks the bodies are stepped outside the lock.
    private fun runStepping(loop: suspend () -> Unit) = runBlocking {
        withTimeout(5000) {
            val ticking = launch { loop() }
            while (ticking.isActive) {
                BlockingFibers.runPending()
                delay(1)
            }
        }
    }
}
