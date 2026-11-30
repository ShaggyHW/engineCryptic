package com.projectx.game.collision

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lets a worker thread read live game memory only while the game thread is parked at a safe point, so it never
 * chases a pointer the game is freeing at that moment. Each game tick [serve] opens a window if the worker is
 * waiting for one; the worker reads through [read] until [budgetNanos] is spent or it calls [release], and the game
 * thread carries on. [maxParkNanos] caps the park, so a stuck worker can never freeze the client.
 */
internal class ReadWindow(
    private val budgetNanos: Long = TimeUnit.MILLISECONDS.toNanos(2),
    private val maxParkNanos: Long = TimeUnit.MILLISECONDS.toNanos(20),
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var wanted = false
    private var open = false
    private var fresh = false
    private var startedAt = 0L

    @Volatile
    var overruns = 0
        private set

    @Volatile
    var windows = 0
        private set

    /** Game thread: when the worker is waiting to read, park here until it hands the window back. */
    fun serve() = lock.withLock {
        if (!wanted) return
        wanted = false
        open = true
        fresh = true
        windows++
        changed.signalAll()
        var left = maxParkNanos
        while (open && left > 0) left = changed.awaitNanos(left)
        if (open) {
            open = false
            overruns++
        }
    }

    /** Worker: runs [read] inside a window, first waiting for the next one when none is open or this one is spent. */
    fun <T> read(read: () -> T): T {
        lock.withLock {
            if (open && !fresh && System.nanoTime() - startedAt >= budgetNanos) close()
            while (!open) {
                wanted = true
                changed.await()
            }
            // The budget runs from the worker's first read: waking the thread can take longer than the budget itself.
            if (fresh) {
                fresh = false
                startedAt = System.nanoTime()
            }
        }
        return read()
    }

    /** Worker: done reading for now; the game thread goes on at once. */
    fun release() = lock.withLock { if (open) close() }

    private fun close() {
        open = false
        changed.signalAll()
    }
}

/** A [LiveWorld] whose every read waits for, and happens inside, a [ReadWindow]. */
internal class WindowedLiveWorld(private val inner: LiveWorld, private val window: ReadWindow) : LiveWorld {
    override fun localTile(): LocalTile? = window.read { inner.localTile() }
    override fun placementStamp(squareX: Int, squareY: Int): Long = window.read { inner.placementStamp(squareX, squareY) }
    override fun placements(squareX: Int, squareY: Int): SquareWalk = window.read { inner.placements(squareX, squareY) }
    override fun dynamic(squareX: Int, squareY: Int): SquareWalk = window.read { inner.dynamic(squareX, squareY) }
    override fun terrain(squareX: Int, squareY: Int): SquareTerrain? = window.read { inner.terrain(squareX, squareY) }
    override fun locType(locType: Long, expectId: Int): LocTypeRead = window.read { inner.locType(locType, expectId) }
}
