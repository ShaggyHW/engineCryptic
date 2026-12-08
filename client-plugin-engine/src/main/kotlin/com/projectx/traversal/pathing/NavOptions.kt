package com.projectx.traversal.pathing

import com.projectx.script.api.Area
import com.projectx.traversal.nodes.ClientAbilities
import world.gregs.voidps.type.Tile

/** How one navpath request is made and its steps mapped. */
class NavOptions(
    var start: Tile? = null,
    var goal: Tile? = null,
) {
    /** The navpath to ask; null asks the launcher's ([NavConfig.baseUrl]). */
    var serviceBaseUrl: String? = null
    var timeoutMs: Long = NavConfig.ROUTE_TIMEOUT_MS
    var skipExecution: Boolean = false

    /** Route to the cheapest tile of this area on `/route_area`; [goal] then only breaks cost ties. */
    var goalArea: Area? = null

    /**
     * The walk is done anywhere in this area (the caller finishes on "inside it"), so the walk nodes' hops count a
     * landing on any of its tiles as reaching the walk's end. Only for a walk whose route ends in it; null when the
     * caller finishes on one exact tile.
     */
    var arrivalArea: Area? = null
    var requirements: List<Pair<String, Int>> = emptyList()
    var jsonActionsOnly: Boolean = true
    var preferChebyshev: Boolean = true

    /** Item teleports and items used on the way; off leaves lodestones, spells and worn-item teleports. */
    var useItems: Boolean = true

    /** Walk past an object step on one plane when the live map shows its far side a short walk away. */
    var skipPassableObjects: Boolean = false

    /** The route is planned with Surge and Dive, but the walk places its own hops on the live map. */
    var clientPlacedAbilities: Boolean = true
    var useAccelerationPotion: Boolean = true

    /**
     * With [useAccelerationPotion], drink the dose on the first walk of this route whose replay projects two or more
     * hops, without the saving floor or the route-end hold; on a teleport's landing at once. Off by default.
     */
    var forceAccelerationPotion: Boolean = false
    var exploreHops: Boolean = true
    var scheduleHops: Boolean = true

    /** False plans and walks with no Surge or Dive at all. */
    var hops: Boolean = true

    /**
     * With [clientPlacedAbilities] and [hops], the walk nodes may cast Escape where it lands well ahead: the player
     * already faces away from the way on, or is turned round by a walk click just behind. Navpath never plans it. On
     * whenever Escape is on the action bar.
     */
    var escape: Boolean = true

    /** How [escape] turns the player round. */
    var escapeTurn: ClientAbilities.EscapeTurn = ClientAbilities.EscapeTurn.SAFE

    /** False asks for a route on foot: no lodestone, spell, item, menu or worn-item teleport. */
    var teleports: Boolean = true
    var surge: SurgeOpt = SurgeOpt.DISABLED
    var dive: DiveOpt = DiveOpt.DISABLED

    /** 0 is the account's stable seed ([NavPathClient.generateSeed]). */
    var seed: Int = 0

    fun copy(): NavOptions = NavOptions(start, goal).also {
        it.serviceBaseUrl = serviceBaseUrl
        it.timeoutMs = timeoutMs
        it.skipExecution = skipExecution
        it.goalArea = goalArea
        it.arrivalArea = arrivalArea
        it.requirements = requirements
        it.jsonActionsOnly = jsonActionsOnly
        it.preferChebyshev = preferChebyshev
        it.useItems = useItems
        it.skipPassableObjects = skipPassableObjects
        it.clientPlacedAbilities = clientPlacedAbilities
        it.useAccelerationPotion = useAccelerationPotion
        it.forceAccelerationPotion = forceAccelerationPotion
        it.exploreHops = exploreHops
        it.scheduleHops = scheduleHops
        it.hops = hops
        it.escape = escape
        it.escapeTurn = escapeTurn
        it.teleports = teleports
        it.surge = surge
        it.dive = dive
        it.seed = seed
    }

    /** [area] as a rectangle, an unset plane taking the goal's. */
    fun toArea(area: NavArea?): Area? {
        area ?: return null
        val plane = area.plane ?: goal?.plane ?: 0
        return Area.Rectangular(area.minX, area.minY, area.maxX, area.maxY, plane)
    }

    /** Whether the route should come back with its geometry: the walk places its own hops along it. */
    val wantsHopWalks: Boolean get() = clientPlacedAbilities && (surge.enabled || dive.enabled)
}
