package org.projectx.core

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Reusable workers, such as a decompression context or an LZMA coder, borrowed for one call and given back. Kept per
 * thread instead, one stays on every thread that ever did the work, and the game's own threads outlive a hot-reloaded
 * engine: the worker's class would keep that engine loaded for the rest of the process.
 */
class Pool<T : Any>(private val create: () -> T) {
    private val idle = ConcurrentLinkedQueue<T>()

    fun <R> use(block: (T) -> R): R {
        val item = idle.poll() ?: create()
        try {
            return block(item)
        } finally {
            idle.offer(item)
        }
    }
}
