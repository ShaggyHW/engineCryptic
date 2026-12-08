package com.projectx.traversal.nodes

import com.projectx.pathfinder.WalkField
import com.projectx.script.Script
import com.projectx.script.api.Area
import com.projectx.traversal.TraversalNode
import com.projectx.traversal.WalkEquivalent
import com.projectx.traversal.local.LocalNav
import world.gregs.voidps.type.Tile

/**
 * Walks to an exact tile with a world or minimap click. Without [customReached], arrival is the server tile on the tile.
 * A tile the live map shows unreachable while the player stands still asks for a new route; a tile too far to click
 * right after the node before it waits for that teleport to land instead of ending the node. With an [arrivalArea] (the
 * walk is done anywhere in it, [customReached] says so) the click goes to the area tile nearest the player by walking.
 */
class TileExactNode @JvmOverloads constructor(
    private val tile: Tile,
    private val minimap: Boolean = false,
    private var customReached: (() -> Boolean)? = null,
    private val arrivalArea: Area? = null,
) : TraversalNode(), WalkEquivalent {
    private var nextClick = 0L
    private var loggedBlocked = false
    private var firstProcessAt = 0L
    private var loggedLandingWait = false

    /** The last pass could not click the far tile and waits for a teleport to land: no stuck check meanwhile. */
    private var waitingForLanding = false
    private val stuck = StuckDetector()

    /**
     * The tile to click: [tile], or with an arrival area the area tile fewest walking steps from the player on the live
     * map (ties keep [tile]). A hop can land on the area's other side, and an area drawn round trees or rocks can have
     * the route's end reached only the long way.
     */
    internal fun clickTile(): Tile {
        val area = arrivalArea ?: return tile
        val me = TraversalSupport.serverTileOrNull()
        if (me == null || me.plane != tile.plane) return tile
        val field = LocalNav.field(me, AREA_CLICK_DEPTH) ?: return tile
        return nearestByWalk(tile, area, field)
    }

    override suspend fun process(script: Script): Boolean {
        if (reached(script)) return false
        val target = clickTile()
        if (!loggedBlocked && LocalNav.trusted(tile) && !LocalNav.walkable(tile)) {
            loggedBlocked = true
            println("[TileExactNode] $tile is blocked on the live map")
        }
        // Standing still at a teleport's take-off the goal reads unreachable; re-routing then clicks the teleport again.
        if (waitingForLanding && System.currentTimeMillis() - firstProcessAt < LANDING_GRACE_MS) {
            stuck.reset()
        } else if (stuck.stuck(TraversalSupport.serverTileOrNull(), TraversalSupport.isMoving()) { LocalNav.distance(it, target, Int.MAX_VALUE) == LocalNav.UNREACHABLE }) {
            println("[TileExactNode] $target is unreachable from ${TraversalSupport.serverTileOrNull()} on the live map")
            stuck.reset()
            if (requestTraversalRepath()) return true
        }
        if (System.currentTimeMillis() < nextClick) return true
        if (alreadyWalkingHere(target)) return true
        val now = System.currentTimeMillis()
        if (firstProcessAt == 0L) firstProcessAt = now
        if (target != tile) {
            println("[TileExactNode] clicking $target, the arrival area's tile nearest by walking from ${TraversalSupport.serverTileOrNull()} (the route ends on $tile)")
        }
        if (!TraversalSupport.walkTo(target, minimap)) {
            // Only a far tile can be a teleport in flight; a close one that won't take a click ends the node.
            val me = TraversalSupport.serverTileOrNull()
            val far = me == null || me.plane != tile.plane || me.getLongestDelta(tile) > FAR_TILES
            if (far && now - firstProcessAt < LANDING_GRACE_MS) {
                waitingForLanding = true
                if (!loggedLandingWait) {
                    loggedLandingWait = true
                    println("[TileExactNode] can't click $tile from $me - waiting up to $LANDING_GRACE_MS ms for a teleport to land")
                }
                TraversalSupport.delayUntil(TraversalSupport.TICK_MS) { traversalStopRequested() || reached(script) }
                return true
            }
            waitingForLanding = false
            return false
        }
        waitingForLanding = false
        TraversalSupport.noteWalkClick(target)
        TraversalSupport.awaitWalk(TraversalSupport.WALK_START_TIMEOUT_MS, WALK_STOP_TIMEOUT_MS) { traversalStopRequested() || reached(script) }
        nextClick = System.currentTimeMillis() + TraversalSupport.clickPacingJitter()
        return true
    }

    /** The walk the player is on already goes here (the last walk node clicked this tile): a second click adds nothing. */
    private fun alreadyWalkingHere(target: Tile): Boolean {
        if (target != TraversalSupport.lastWalkClickOrNull()) return false
        if (TraversalSupport.recentlyClicked(target, TraversalSupport.WALK_START_TIMEOUT_MS)) return true
        return TraversalSupport.isMoving()
    }

    override fun reached(script: Script): Boolean {
        customReached?.let { return it() }
        return TraversalSupport.serverTileOrNull() == tile
    }

    override fun routeTiles(): List<Tile> = listOf(tile)

    /** Passable only when standing on the tile is all it asks; a custom predicate may want more. */
    override fun passableNow(): Boolean = customReached == null

    override fun walkThrough(): Boolean = false

    override fun copy(): TraversalNode = TileExactNode(tile, minimap, customReached, arrivalArea)

    override fun toString() = "[$tile, minimap=$minimap]"

    companion object {
        /** Arrival areas with more tiles than this click [tile] as before. */
        const val AREA_CLICK_MAX_TILES = 400

        /** How far the walking search for the nearest area tile goes. */
        const val AREA_CLICK_DEPTH = 48

        /** [clickTile] against a given field. */
        internal fun nearestByWalk(tile: Tile, area: Area, field: WalkField): Tile {
            val tiles = area.getCoordinates()
            if (tiles.isEmpty() || tiles.size > AREA_CLICK_MAX_TILES) return tile
            var best = tile
            var bestSteps = field.distanceTo(tile)
            for (t in tiles) {
                if (t.plane != tile.plane) continue
                val d = field.distanceTo(t)
                if (d >= 0 && (bestSteps < 0 || d < bestSteps)) {
                    bestSteps = d
                    best = t
                }
            }
            return best
        }

        /** How long a walk click that can't be sent waits for a teleport to land; casts take ~3-5 s. */
        const val LANDING_GRACE_MS = 10_000L
        private const val FAR_TILES = 40
        private const val WALK_STOP_TIMEOUT_MS = 15_000L
    }
}
