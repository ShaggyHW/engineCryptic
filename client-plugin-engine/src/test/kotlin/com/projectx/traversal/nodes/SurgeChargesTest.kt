package com.projectx.traversal.nodes

import world.gregs.voidps.gameval.Gameval
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Double Surge's and Double Escape's charges from the game's cooldown varps (numbers from live casts). */
class SurgeChargesTest {

    private fun varp(name: String) = Gameval.requireId(Gameval.VAR_PLAYER, name)

    private val surgeStart = varp("combatv2_cooldown_magic_surge_start")
    private val surgeCharge2Start = varp("combatv2_cooldown_magic_surge_charge2_start")
    private val diveStart = varp("combatv2_cooldown_attack_bladed_dive_start")
    private val escapeStart = varp("combatv2_cooldown_ranged_escape_start")
    private val escapeCharge2Start = varp("combatv2_cooldown_ranged_escape_charge2_start")

    @AfterTest
    fun tearDown() = SurgeCharges.resetForTests()

    @Test
    fun `charges at a tick from END and CHARGE2_END`() {
        assertEquals(2, SurgeCharges.charges(61000, 57858, 57861))
        assertEquals(1, SurgeCharges.charges(61460, 57858, 61475))
        assertEquals(0, SurgeCharges.charges(61474, 61475, 61490))
        assertEquals(1, SurgeCharges.charges(61475, 61475, 61490))
        assertEquals(2, SurgeCharges.charges(61490, 61475, 61490))
    }

    @Test
    fun `the clock is set by a START that rises, the smaller of two a tick apart`() {
        SurgeCharges.resetForTests()
        SurgeCharges.onVarp(surgeCharge2Start, 57841, 100)
        assertEquals(Long.MIN_VALUE, SurgeCharges.offset(), "a first-seen stamp sets no clock")
        SurgeCharges.onVarp(surgeCharge2Start, 61458, 9548)
        assertEquals(51910, SurgeCharges.offset())
        SurgeCharges.onVarp(surgeStart, 57844, 9550)
        SurgeCharges.onVarp(surgeStart, 61473, 9562)
        assertEquals(51910, SurgeCharges.offset(), "a tick off keeps the smaller")
        SurgeCharges.onVarp(surgeStart, 61473, 9600)
        assertEquals(51910, SurgeCharges.offset(), "an unchanged re-send leaves it")
        SurgeCharges.onVarp(diveStart, 1, 9600)
        SurgeCharges.onVarp(diveStart, 62000, 9990)
        assertEquals(52010, SurgeCharges.offset(), "a jump re-sets it")
        SurgeCharges.onVarp(12345, 99999, 9999)
        assertEquals(52010, SurgeCharges.offset(), "other varps are ignored")
    }

    @Test
    fun `Escape's stamps set the clock as Surge's do`() {
        SurgeCharges.resetForTests()
        SurgeCharges.onVarp(escapeCharge2Start, 210752, 1768)
        assertEquals(Long.MIN_VALUE, SurgeCharges.offset())
        SurgeCharges.onVarp(escapeCharge2Start, 210788, 1804)
        assertEquals(210788L - 1804, SurgeCharges.offset())
        SurgeCharges.onVarp(escapeStart, 0, 1830)
        SurgeCharges.onVarp(escapeStart, 210823, 1839)
        assertEquals(210788L - 1804, SurgeCharges.offset())
        assertEquals(0, SurgeCharges.charges(210824, 210828, 210840))
        assertEquals(1, SurgeCharges.charges(210828, 210828, 210840))
    }

    @Test
    fun `Escape's cooldown varps are the ones the game stamps`() {
        assertEquals(982, escapeStart)
        assertEquals(983, varp("combatv2_cooldown_ranged_escape_end"))
        assertEquals(8665, escapeCharge2Start)
        assertEquals(8666, varp("combatv2_cooldown_ranged_escape_charge2_end"))
        assertEquals(44245, Gameval.requireId(Gameval.VARBIT, "dino_agility_double_escape_unlocked"))
    }
}
