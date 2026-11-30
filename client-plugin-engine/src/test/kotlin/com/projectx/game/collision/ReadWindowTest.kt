package com.projectx.game.collision

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadWindowTest {
    private val serving = AtomicBoolean(false)

    private fun ReadWindow.serveIfWanted(): Boolean {
        val before = windows
        serve()
        return windows > before
    }

    private fun ReadWindow.serveTracked() {
        serving.set(true)
        try {
            serve()
        } finally {
            serving.set(false)
        }
    }

    @Test
    fun `a tick with no worker waiting does not park the game thread`() {
        val window = ReadWindow()
        val started = System.nanoTime()
        window.serve()
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(5))
    }

    @Test
    fun `a read waits for the game thread and happens while it is parked`() {
        val window = ReadWindow(maxParkNanos = TimeUnit.SECONDS.toNanos(5))
        val readDuringServe = AtomicBoolean(false)
        val done = CountDownLatch(1)
        val worker = thread {
            window.read { readDuringServe.set(serving.get()) }
            window.release()
            done.countDown()
        }
        assertFalse(done.await(100, TimeUnit.MILLISECONDS), "nothing is read before the game thread opens a window")
        while (done.count > 0) window.serveTracked()
        worker.join(2000)
        assertTrue(readDuringServe.get())
        assertEquals(0, window.overruns)
    }

    @Test
    fun `a worker that keeps the window is cut off by the cap`() {
        val window = ReadWindow(maxParkNanos = TimeUnit.MILLISECONDS.toNanos(50))
        val inside = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        val worker = thread {
            window.read {
                inside.countDown()
                letGo.await(5, TimeUnit.SECONDS)
            }
        }
        val started = System.nanoTime()
        while (inside.count > 0) window.serve()
        val parked = System.nanoTime() - started
        letGo.countDown()
        worker.join(2000)
        assertTrue(parked < TimeUnit.SECONDS.toNanos(2), "the game thread went on without the worker")
        assertEquals(1, window.overruns)
    }

    @Test
    fun `many quick reads share one window however long the worker took to wake`() {
        val window = ReadWindow(budgetNanos = TimeUnit.MILLISECONDS.toNanos(50), maxParkNanos = TimeUnit.SECONDS.toNanos(5))
        val reads = CountDownLatch(200)
        val worker = thread {
            repeat(200) { window.read { reads.countDown() } }
            window.release()
        }
        var ticks = 0
        while (reads.count > 0 && ticks < 2_000) {
            window.serve()
            ticks++
            Thread.sleep(1)
        }
        worker.join(2000)
        assertEquals(0, reads.count)
        assertTrue(window.windows <= 3, "200 quick reads took ${window.windows} windows")
    }

    @Test
    fun `a spent budget hands the window back before the next read`() {
        val window = ReadWindow(budgetNanos = 0L, maxParkNanos = TimeUnit.SECONDS.toNanos(5))
        val reads = CountDownLatch(2)
        val worker = thread {
            window.read { reads.countDown() }
            window.read { reads.countDown() }
            window.release()
        }
        var serves = 0
        while (reads.count > 0 && serves < 2_000) {
            if (window.serveIfWanted()) serves++ else Thread.sleep(1)
        }
        worker.join(2000)
        assertEquals(0, reads.count)
        assertTrue(serves >= 2, "each read needed its own window")
    }
}
