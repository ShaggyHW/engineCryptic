package com.projectx.script

import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * A body of code that runs on the calling thread until it [yields][yieldCurrent], then picks up where it left off on
 * the next [resume]: the JDK's own continuations, which virtual threads are built on. Needs the JVM started with
 * `--add-exports java.base/jdk.internal.vm=ALL-UNNAMED`; [available] is false without it.
 */
internal class Fiber(body: Runnable) {
    private val continuation: Any = Jdk.require().newContinuation.newInstance(Jdk.require().scope, body)

    var failure: Throwable? = null
        private set

    val done: Boolean get() = Jdk.require().isDone.invoke(continuation) as Boolean

    /** Runs the body until it yields or ends; a throw from the body is kept in [failure], not passed on. */
    fun resume() {
        try {
            Jdk.require().run.invoke(continuation)
        } catch (e: InvocationTargetException) {
            failure = e.targetException
        }
    }

    private class Jdk(
        val scope: Any,
        val newContinuation: Constructor<*>,
        val run: Method,
        val isDone: Method,
        val yieldTo: Method,
    ) {
        companion object {
            private val loaded: Result<Jdk> by lazy {
                runCatching {
                    val scopeClass = Class.forName("jdk.internal.vm.ContinuationScope")
                    val continuationClass = Class.forName("jdk.internal.vm.Continuation")
                    Jdk(
                        scope = scopeClass.getConstructor(String::class.java).newInstance("projectx-scripts"),
                        newContinuation = continuationClass.getConstructor(scopeClass, Runnable::class.java),
                        run = continuationClass.getMethod("run"),
                        isDone = continuationClass.getMethod("isDone"),
                        yieldTo = continuationClass.getMethod("yield", scopeClass),
                    )
                }
            }

            fun require(): Jdk = loaded.getOrThrow()

            fun available(): Boolean = loaded.isSuccess
        }
    }

    companion object {
        val available: Boolean get() = Jdk.available()

        /** Pauses the fiber running on this thread; only valid inside [resume]. */
        fun yieldCurrent() {
            val jdk = Jdk.require()
            try {
                jdk.yieldTo.invoke(null, jdk.scope)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }
}
