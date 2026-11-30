package com.projectx.script.api

import com.projectx.script.Script
import com.projectx.store.Entitlements
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StopGuardTest {
    private class Boss : Script() {
        var inFight = true
        override suspend fun loop() = Unit
    }

    @Test
    fun `a script that never says is safe to stop`() {
        assertTrue(StopGuards.safeToStop(Boss()))
    }

    @Test
    fun `a script is stopped only once it says it is safe`() {
        val boss = Boss()
        boss.stopOnlyWhen { !boss.inFight }
        assertFalse(StopGuards.safeToStop(boss))
        boss.inFight = false
        assertTrue(StopGuards.safeToStop(boss))
    }

    @Test
    fun `a check that throws counts as safe, so access ending still stops the script`() {
        val boss = Boss()
        boss.stopOnlyWhen { error("broken check") }
        assertTrue(StopGuards.safeToStop(boss))
    }

    @Test
    fun `the wait for a safe moment ends after fifteen minutes whatever the script says`() {
        assertTrue(Entitlements.stopsNow(0L, safe = true))
        assertFalse(Entitlements.stopsNow(TimeUnit.MINUTES.toNanos(14), safe = false))
        assertTrue(Entitlements.stopsNow(TimeUnit.MINUTES.toNanos(15), safe = false))
    }

    @Test
    fun `a stopped script's check is forgotten`() {
        val boss = Boss()
        boss.stopOnlyWhen { false }
        StopGuards.keepOnly(emptyList())
        assertTrue(StopGuards.safeToStop(boss))
    }
}
