package com.projectx.script.api

import com.projectx.script.Script
import java.util.concurrent.ConcurrentHashMap
import java.util.function.BooleanSupplier

/**
 * Tells the engine when this script may be stopped for it. When the player's access to a store script ends, the
 * engine waits until [safe] says yes - between kills, at the bank - before stopping it, for at most 15 minutes, so a
 * lapsed subscription never cuts a boss fight short. [safe] is asked on the game thread. Java:
 * `StopGuardKt.stopOnlyWhen(this, () -> !inFight)`.
 */
fun Script.stopOnlyWhen(safe: BooleanSupplier) = StopGuards.set(this, safe)

internal object StopGuards {
    private val guards = ConcurrentHashMap<Script, BooleanSupplier>()

    fun set(script: Script, safe: BooleanSupplier) {
        guards[script] = safe
    }

    /** A script that never said, or whose check throws, is safe to stop: access ending always wins in the end. */
    fun safeToStop(script: Script): Boolean {
        val guard = guards[script] ?: return true
        return try {
            guard.asBoolean
        } catch (e: Exception) {
            println("[store] ${script.javaClass.simpleName}'s stop check threw $e; stopping it")
            true
        }
    }

    fun keepOnly(running: Collection<Script>) {
        guards.keys.retainAll(running.toSet())
    }
}
