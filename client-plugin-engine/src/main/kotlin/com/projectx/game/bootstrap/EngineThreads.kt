package com.projectx.game.bootstrap

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService

/**
 * The engine's long-lived executors, shut down with the engine. A thread left running after a hot reload keeps the
 * unloaded engine's whole classloader alive, so every reload would otherwise leave another engine in memory.
 *
 * HTTP clients are deliberately not shut down here: shutting one down stores an exception whose stack trace names
 * this engine's classes, inside a client the JDK's cleaner holds until nothing references it, which then never
 * happens. Left alone, a client is cleaned up once its engine is unreachable.
 */
internal object EngineThreads {
    private val executors = CopyOnWriteArrayList<ExecutorService>()

    fun <T : ExecutorService> owned(executor: T): T = executor.also { executors += it }

    fun shutdownAll() {
        executors.forEach { it.shutdownNow() }
        executors.clear()
    }
}
