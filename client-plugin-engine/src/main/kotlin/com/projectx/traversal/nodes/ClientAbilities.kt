package com.projectx.traversal.nodes

import com.projectx.script.api.Area

/**
 * Which movement abilities a walk node may cast on its own, where the live map shows a clear hop along the route and
 * the ability is ready. [NONE] for walks that must only walk. [accelerationPotion]: may also drink a Powerburst of
 * acceleration where a run of hops pays for it. [exploreHops]: on a hop-learning client, may also cast probes across
 * edges the map calls blocked. [scheduleHops]: a ready hop may be kept for a better spot ahead instead of going at once.
 * [forceAccelerationPotion]: drink without the saving checks. [arrivalArea]: the walk is done anywhere in it, so a hop
 * landing on any of its tiles reaches the walk's end. [escape]: may cast Escape (client-placed only; navpath never plans
 * it), turning the player round as [escapeTurn] says.
 */
data class ClientAbilities @JvmOverloads constructor(
    val surge: Boolean,
    val dive: Boolean,
    val accelerationPotion: Boolean = false,
    val exploreHops: Boolean = true,
    val scheduleHops: Boolean = true,
    val forceAccelerationPotion: Boolean = false,
    val arrivalArea: Area? = null,
    val escape: Boolean = false,
    val escapeTurn: EscapeTurn = EscapeTurn.SAFE,
) {
    /**
     * How a walk turns the player round for Escape. [SAFE]: a click on the tile just behind sent with Escape when both
     * charges are up, else the click first and Escape once the player faces back. [QUICK]: a click several tiles
     * straight back, Escape about 250 ms later wherever the player is, and the walk click on straight after it.
     */
    enum class EscapeTurn { SAFE, QUICK }

    fun any(): Boolean = surge || dive || escape

    companion object {
        @JvmField
        val NONE = ClientAbilities(surge = false, dive = false, accelerationPotion = false, exploreHops = false, scheduleHops = false)

        /**
         * Milliseconds until Surge (every charge), Dive and Escape (every charge) on the action bar are all back off
         * cooldown; 0 when they are.
         */
        @JvmStatic
        fun msUntilRecharged(): Long = HopCharges.msUntilRecharged()
    }
}
