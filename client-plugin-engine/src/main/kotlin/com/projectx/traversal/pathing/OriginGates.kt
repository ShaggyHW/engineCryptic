package com.projectx.traversal.pathing

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.projectx.script.api.Area
import com.projectx.script.api.BankLocation
import com.projectx.script.api.interfaces
import com.projectx.traversal.local.LocalNav
import com.projectx.util.FeatureIds
import world.gregs.voidps.gameval.Gameval
import world.gregs.voidps.type.Tile
import kotlin.math.abs
import kotlin.math.max

/**
 * Origin gates: teleports usable only inside certain areas, sent with every navpath request as
 * `profile.originGates = [{key, areas: [[minX, minY, maxX, maxY, plane], ...]}]`. The service turns a gated key's
 * teleports into hops from the nav-web tiles inside its areas, so a route walks into the area before using one.
 *
 * The Disk of returning's `Scan`: [DISC_KEY] opens its destination menu only inside a [BankLocation] flagged
 * [BankLocation.canUseDiscOfReturning], or on [DISC_RETURN_SPOT]; [DISC_BACK_KEY] goes back from anywhere in
 * [BEHIND_THE_SCENES] or [LIFE_ALTAR]. Anywhere else `Scan` opens a refusal box ([discRefused]).
 */
object OriginGates {
    const val DISC_OF_RETURNING = "gower_disc_of_returning"
    const val DISC_KEY = "hasDiscOfReturning"
    const val DISC_BACK_KEY = "hasDiscOfReturningBack"

    /** Where the way back lands; the disk's destination menu also opens here. */
    val DISC_RETURN_SPOT = Area.Rectangular(2980, 9804, 2985, 9807, 0)

    /** An endless east-west loop: the span recorded (its x never ends). */
    val BEHIND_THE_SCENES = Area.Rectangular(1094, 5388, 1279, 5427, 1)
    val LIFE_ALTAR = Area.Rectangular(1046, 5535, 1067, 5556, 1)

    private const val REFUSAL_TEXT = "disk of returning squishes"
    private const val REFUSAL_COMPONENTS = 24

    private val refusalInterface = FeatureIds("OriginGates") { Gameval.requireId(Gameval.INTERFACE, "mesbox_v2") }

    /** Where `Scan` opens the destination menu: flagged banks, then the return spot. */
    fun discMenuOrigins(): List<Area.Rectangular> =
        BankLocation.entries.filter { it.canUseDiscOfReturning }.map { it.area.toRectangular() } + DISC_RETURN_SPOT

    /** Where `Scan` offers the way back. */
    fun discBackOrigins(): List<Area.Rectangular> = listOf(BEHIND_THE_SCENES, LIFE_ALTAR)

    /** True when `Scan` on the disk does something at [tile] (either use). */
    fun discUsableAt(tile: Tile?): Boolean {
        tile ?: return false
        return discMenuOrigins().any { it.contains(tile) } || discBackOrigins().any { it.contains(tile) }
    }

    /**
     * The nearest tile within [maxDist] (Chebyshev, same plane) where the disk works, skipping tiles the live map knows
     * are blocked; null when none. A route's last 1-2 tile move into the area can count as reached early, so the disk's
     * step finishes the approach itself.
     */
    fun nearestDiscTile(at: Tile?, maxDist: Int): Tile? {
        at ?: return null
        var best: Tile? = null
        var bestD = Int.MAX_VALUE
        for (area in discMenuOrigins() + discBackOrigins()) {
            val lo = area.getBottomLeft()
            val hi = area.getTopRight()
            if (lo.plane != at.plane) continue
            for (x in max(lo.x, at.x - maxDist)..minOf(hi.x, at.x + maxDist)) {
                for (y in max(lo.y, at.y - maxDist)..minOf(hi.y, at.y + maxDist)) {
                    val dx = abs(x - at.x)
                    val dy = abs(y - at.y)
                    // Chebyshev first, then Manhattan: a straight step beats a diagonal one.
                    val d = max(dx, dy) * 64 + dx + dy
                    if (d >= bestD) continue
                    val tile = Tile.of(x, y, at.plane)
                    if (LocalNav.trusted(tile) && !LocalNav.walkable(tile)) continue
                    best = tile
                    bestD = d
                }
            }
        }
        return best
    }

    /** The refusal box is up: the disk was used outside every valid area. */
    fun discRefused(): Boolean {
        val id = refusalInterface.get() ?: return false
        return runCatching {
            if (!interfaces.isOpen(id)) return false
            (0 until REFUSAL_COMPONENTS).any { c ->
                interfaces.getComponent(id, c)?.text?.lowercase()?.contains(REFUSAL_TEXT) == true
            }
        }.getOrDefault(false)
    }

    /**
     * The `originGates` value for a route request. Always sent: a gate whose key the profile does not satisfy costs the
     * service nothing, and leaving it out would let a gated teleport be planned from anywhere.
     */
    fun json(): JsonArray = JsonArray().apply {
        add(gate(DISC_KEY, discMenuOrigins()))
        add(gate(DISC_BACK_KEY, discBackOrigins()))
    }

    private fun gate(key: String, areas: List<Area.Rectangular>): JsonObject = JsonObject().apply {
        addProperty("key", key)
        add("areas", JsonArray().apply {
            for (area in areas) {
                val lo = area.getBottomLeft()
                val hi = area.getTopRight()
                // navpath reads the corners as integers: a `2980.0` is refused (HTTP 422).
                add(JsonArray().apply {
                    add(lo.x)
                    add(lo.y)
                    add(hi.x)
                    add(hi.y)
                    add(lo.plane)
                })
            }
        })
    }
}
