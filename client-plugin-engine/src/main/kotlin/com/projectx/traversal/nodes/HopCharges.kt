package com.projectx.traversal.nodes

import com.projectx.script.api.actionbarAbilities
import com.projectx.script.api.diveAbility
import com.projectx.traversal.pathing.PathingTraversal
import org.projectx.core.game.combat.Ability

/**
 * Surge, Dive and Escape casts as every walker sees them. The cooldown readout trails a cast for a moment, so a hop just
 * sent is marked spent and counts as on cooldown for up to [SPENT_MAX_MS]; shared, so a new walk node does not cast it
 * again. Surge and Escape also share a global cooldown ([surgeLockedUntil], [escapeLockedUntil]).
 */
internal object HopCharges {
    /** A spent mark overrides the cooldown readout for at most this long after the cast. */
    const val SPENT_MAX_MS = 2_500L

    /** The readout's off-cooldown threshold: one tick. */
    private const val READY_LEFT_MS = 600L

    @Volatile
    var surgeSpent = false

    @Volatile
    var diveSpent = false

    @Volatile
    var surgeSpentAt = 0L

    @Volatile
    var diveSpentAt = 0L

    /** Escape's own: its cooldown is not Surge's, and with Double Escape it has two charges like Double Surge. */
    @Volatile
    var escapeUsableAt = 0L

    @Volatile
    var escapeSpent = false

    @Volatile
    var escapeSpentAt = 0L

    /** When the walker last sent an Escape; 0 before the first. */
    @Volatile
    var escapeSentAt = 0L

    /** When the first dive within [EscapeRules.DIVE_AFTER_ESCAPE_BACK_MS] of an escape was sent; 0 before. */
    @Volatile
    var backDiveAt = 0L

    /** An Escape was sent: no Surge before this (wall-clock ms). */
    @Volatile
    var surgeLockedUntil = 0L

    /** A Surge was sent: no Escape before this (wall-clock ms). */
    @Volatile
    var escapeLockedUntil = 0L

    /** Drops the Surge / Escape shared cooldown: another node came between them ([why], logged when one was on). */
    fun clearSharedLock(why: String) {
        val now = System.currentTimeMillis()
        if (surgeLockedUntil > now || escapeLockedUntil > now) println("[hops] Surge / Escape shared cooldown dropped: $why")
        surgeLockedUntil = 0
        escapeLockedUntil = 0
    }

    /** Two surge charges: back-to-back surges are real, and the first charge never shows on the readout. */
    fun doubleSurge(): Boolean = SurgeCharges.doubled(SurgeCharges.Hop.SURGE)

    /** Two escape charges, as [doubleSurge]. */
    fun doubleEscape(): Boolean = SurgeCharges.doubled(SurgeCharges.Hop.ESCAPE)

    /** Dive or Bladed Dive, whichever is on the action bar. */
    fun diveOnBar(): Ability? = runCatching { diveAbility }.getOrNull()

    private fun onBar(ability: Ability): Boolean = runCatching { actionbarAbilities[ability.type] != null }.getOrDefault(false)

    /** The ability's cooldown outside a burst, read as the route request reads it. */
    fun fullCooldownMs(ability: Ability): Long =
        PathingTraversal.abilityCooldownMs(ability, ability.type.cooldownParamTicks * TraversalSupport.TICK_MS)

    private fun readoutMs(ability: Ability): Long = ability.type.cooldownMsIgnoreGCD()

    /**
     * Double Surge with both charges up, read from the game's charge varps ([SurgeCharges]) once a cast has set their
     * clock. Until then, guessed: no surge cast by the walker for a whole cooldown (each charge recharges from its own use).
     */
    fun secondSurgeCharge(): Boolean {
        // A surge sent in the last SPENT_MAX_MS: its stamp may not be in yet, and no charge comes back that soon.
        if (surgeSpentAt > 0 && System.currentTimeMillis() - surgeSpentAt < SPENT_MAX_MS) return false
        val ready = SurgeCharges.ready(SurgeCharges.Hop.SURGE)
        if (ready >= 0) return ready == 2
        return doubleSurge() && (surgeSpentAt == 0L || System.currentTimeMillis() - surgeSpentAt > fullCooldownMs(Ability.SURGE))
    }

    /** Cooldown left on [ability], 0 when it can be cast; just cast, the spent mark reads as a full cooldown. */
    fun cooldownLeftMs(ability: Ability, surge: Boolean): Long {
        val spent = if (surge) surgeSpent else diveSpent
        val at = if (surge) surgeSpentAt else diveSpentAt
        val left = readoutMs(ability)
        if (spent && System.currentTimeMillis() - at < SPENT_MAX_MS && left <= READY_LEFT_MS) return Long.MAX_VALUE
        return if (left <= READY_LEFT_MS) 0 else left
    }

    /**
     * How long until every hop on the action bar is back: Surge and Escape with all their charges and Dive off cooldown;
     * 0 when they are. The game's charge varps say when both charges are up once their clock is set; a cast the walker
     * sent within [SPENT_MAX_MS] counts until its stamp is surely in. A hop cast by hand is seen only through the readout
     * and the varps.
     */
    fun msUntilRecharged(): Long {
        val now = System.currentTimeMillis()
        var wait = 0L
        if (onBar(Ability.SURGE)) wait = maxOf(wait, chargedWait(Ability.SURGE, SurgeCharges.Hop.SURGE, surgeSpentAt, doubleSurge(), now))
        val dive = diveOnBar()
        if (dive != null) {
            wait = maxOf(wait, readoutMs(dive))
            if (diveSpentAt > 0 && dive.offCdIgnoreGCD) wait = maxOf(wait, diveSpentAt + SPENT_MAX_MS - now)
        }
        if (onBar(Ability.ESCAPE)) wait = maxOf(wait, chargedWait(Ability.ESCAPE, SurgeCharges.Hop.ESCAPE, escapeSpentAt, doubleEscape(), now))
        return maxOf(0L, wait)
    }

    private fun chargedWait(ability: Ability, hop: SurgeCharges.Hop, spentAt: Long, charges: Boolean, now: Long): Long {
        var wait = readoutMs(ability)
        val both = SurgeCharges.ticksUntilBoth(hop)
        if (both >= 0) wait = maxOf(wait, both * TraversalSupport.TICK_MS)
        if (spentAt > 0 && (both < 0 || now - spentAt < SPENT_MAX_MS)) {
            val back = spentAt + if (charges) fullCooldownMs(ability) else SPENT_MAX_MS
            if (charges || ability.offCdIgnoreGCD) wait = maxOf(wait, back - now)
        }
        return wait
    }
}
