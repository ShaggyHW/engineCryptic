package com.projectx.script.api

import com.projectx.game.interfaces.IFSlot
import com.projectx.game.nxt.interfaces.InterfaceComponent
import com.projectx.quest.runtime.CacheQuests
import com.projectx.script.Script
import org.projectx.core.game.skill.Skill
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.type.data.AchievementLink
import world.gregs.voidps.cache.type.data.AchievementProgressRequirement
import world.gregs.voidps.cache.type.data.AchievementSkillRequirement
import world.gregs.voidps.cache.type.data.AchievementType
import world.gregs.voidps.cache.type.data.DbRowType
import world.gregs.voidps.gameval.Gameval
import world.gregs.voidps.type.Tile

/** Whether the player has done an Adventure Guide node. */
enum class AdventureNodeStatus {
    COMPLETE,
    INCOMPLETE,

    /** The node is done by something the engine cannot check yet, such as a boss kill or a drop. */
    UNKNOWN,
}

/** A journey of the Adventure Guide: the Hero's Journey and its tiers. */
class AdventureJourney internal constructor(
    val row: Int,
    val name: String,
    val tiers: List<AdventureTier>,
)

/** A tier of a journey. Its golden path is the nodes that must be done to finish the tier. */
class AdventureTier internal constructor(
    val row: Int,
    val number: Int,
    val name: String,
    val rewardName: String,
    val rewardDescription: String,
    val nodes: List<AdventureTierNode>,
    private val goldenPathVar: VarRef?,
    private val completeVar: VarRef?,
) {
    val goldenPath: List<AdventureNode> get() = nodes.filter { it.goldenPath }.map { it.node }

    val isGoldenPathComplete: Boolean get() = goldenPathVar?.read()?.let { it != 0 } == true

    /** Every node of the tier done, golden path and side nodes alike, as the server records it. */
    val isComplete: Boolean get() = completeVar?.read()?.let { it != 0 } == true

    override fun toString() = "Tier $number: $name"
}

/** A node as a tier lays it out: its [column] and [row] on the tier's map, and whether it is on the golden path. */
class AdventureTierNode internal constructor(
    val node: AdventureNode,
    val goldenPath: Boolean,
    val column: Int,
    val row: Int,
    internal val layoutIndex: Int,
)

/** A path: a themed chain of nodes, such as "Becoming a Blacksmith". */
class AdventurePath internal constructor(
    val row: Int,
    val name: String,
    val nodes: List<AdventureNode>,
) {
    val isComplete: Boolean get() = nodes.isNotEmpty() && nodes.all { it.status == AdventureNodeStatus.COMPLETE }

    override fun toString() = name
}

/** One step of the guide, such as "Smelt a Bronze Bar". [achievement] and [quest] are -1 when the node has none. */
class AdventureNode internal constructor(
    val row: Int,
    val name: String,
    val description: String,
    @get:JvmName("getLocation") val location: Tile?,
    val achievement: Int,
    val quest: Int,
    private val pathRow: Int,
    private val criteria: List<NodeCriterion>,
) {
    /** The path this node opens, when it is a path's entry on a tier. */
    val path: AdventurePath? get() = if (pathRow < 0) null else AdventureGuide.path(pathRow)

    val status: AdventureNodeStatus get() = NodeCriterion.statusOf(criteria)

    val isComplete: Boolean get() = status == AdventureNodeStatus.COMPLETE

    override fun toString() = name
}

/**
 * The Adventure Guide: the journey, tiers, paths and nodes from the game cache, which tiers and nodes the player has
 * done, and the guide window.
 */
object AdventureGuide {

    @JvmStatic
    val journeys: List<AdventureJourney> get() = content.journeys

    /** The tiers of the Hero's Journey, in order. */
    @JvmStatic
    val tiers: List<AdventureTier> get() = content.journeys.firstOrNull()?.tiers.orEmpty()

    @JvmStatic
    val paths: List<AdventurePath> get() = content.paths.values.toList()

    @JvmStatic
    val nodes: List<AdventureNode> get() = content.nodes.values.toList()

    @JvmStatic
    fun tier(number: Int): AdventureTier? = tiers.firstOrNull { it.number == number }

    @JvmStatic
    fun node(row: Int): AdventureNode? = content.nodes[row]

    /** By the name the guide shows, ignoring case. */
    @JvmStatic
    fun node(name: String): AdventureNode? = content.nodes.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

    @JvmStatic
    fun path(row: Int): AdventurePath? = content.paths[row]

    @JvmStatic
    fun path(name: String): AdventurePath? = content.paths.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** The first tier whose golden path is not done; null once every tier's is. */
    @JvmStatic
    val currentTier: AdventureTier? get() = tiers.firstOrNull { !it.isGoldenPathComplete }

    /** The node the player tracks on the HUD, if any. */
    @JvmStatic
    val trackedNode: AdventureNode? get() = node(varps.getVar(TRACKED_NODE))

    /** The tier the journey window shows. */
    @JvmStatic
    val selectedTier: AdventureTier? get() = tier(varps.getVarBit(SELECTED_TIER) + 1)

    /** The node picked on the selected tier, whose details the window shows. */
    @JvmStatic
    val selectedNode: AdventureNode?
        get() {
            val index = varps.getVarBit(SELECTED_NODE)
            return selectedTier?.nodes?.firstOrNull { it.layoutIndex == index }?.node
        }

    /** Whether the journey window is open. */
    @JvmStatic
    val isOpen: Boolean get() = interfaces.isOpen(JOURNEY_INTERFACE)

    /** Whether the window listing every path is open. */
    @JvmStatic
    val isPathsOpen: Boolean get() = interfaces.isOpen(PATHS_INTERFACE)

    /** The tier containing [node], the first when several show it. */
    @JvmStatic
    fun tierOf(node: AdventureNode): AdventureTier? = tiers.firstOrNull { tier -> tier.nodes.any { it.node.row == node.row } }

    internal fun clickOpen(): Boolean =
        TRACKER_GUIDE_BUTTON.click(1) || (isComponentOnScreen(MINIMAP_GUIDE_BUTTON.interfaceId, MINIMAP_GUIDE_BUTTON.componentId) && MINIMAP_GUIDE_BUTTON.click(1))

    // Each tier entry and node in the journey window is a layer of parts; the click lands on one part, a fixed number
    // of slots after the layer's own.
    private const val TIER_ENTRY_CLICK_PART = 2
    private const val NODE_CLICK_PART = 10

    internal fun clickTier(tier: AdventureTier): Boolean {
        val entries = createdChildren(TIER_LIST).sortedByDescending { it.parentRelY }
        val entry = entries.getOrNull(tier.number - 1) ?: return false
        return IFSlot(TIER_LIST.interfaceId, TIER_LIST.componentId, entry.slotId + TIER_ENTRY_CLICK_PART).click(1)
    }

    internal fun clickNode(node: AdventureTierNode): Boolean {
        val widget = createdChildren(JOURNEY_NODES).getOrNull(node.layoutIndex) ?: return false
        return IFSlot(JOURNEY_NODES.interfaceId, JOURNEY_NODES.componentId, widget.slotId + NODE_CLICK_PART).click(1)
    }

    internal fun clickClose(): Boolean {
        val button = createdChildren(WINDOW_CLOSE).firstOrNull { it.optionIndexOf(CLOSE_OPTION) > 0 } ?: return false
        return IFSlot(WINDOW_CLOSE.interfaceId, WINDOW_CLOSE.componentId, button.slotId).click(button.optionIndexOf(CLOSE_OPTION))
    }

    private fun createdChildren(slot: IFSlot): List<InterfaceComponent> =
        interfaces.getComponent(slot.interfaceId, slot.componentId)?.createdChildren.orEmpty()

    private const val CLOSE_OPTION = "Close Window"

    private val TRACKED_NODE by lazy { Gameval.requireId(Gameval.VAR_PLAYER, "adventure_guide_tracked_node") }
    private val SELECTED_TIER by lazy { Gameval.requireId(Gameval.VARBIT_PLAYER, "adventure_guide_selected_tier") }
    private val SELECTED_NODE by lazy { Gameval.requireId(Gameval.VARBIT_PLAYER, "adventure_guide_selected_node_index") }
    private val TIER_LIST by lazy { slotNamed("adventure_guide_journey_main:left_panel_list") }
    private val JOURNEY_NODES by lazy { slotNamed("adventure_guide_journey_main:journey_contents") }
    private val WINDOW_CLOSE by lazy { slotNamed("toplevel_v2:parent_resizeable_window_close_button") }
    private val MINIMAP_GUIDE_BUTTON by lazy { slotNamed("toplevel_v2_minimap_classic:adventure_guide") }
    private val TRACKER_GUIDE_BUTTON by lazy { slotNamed("cheevo_tracker:button_layer").let { IFSlot(it.interfaceId, it.componentId, TRACKER_GUIDE_SLOT) } }
    private const val TRACKER_GUIDE_SLOT = 1

    private fun slotNamed(name: String): IFSlot = Gameval.requireComponentHash(name).let { IFSlot(it ushr 16, it and 0xFFFF) }
    private val JOURNEY_INTERFACE by lazy { Gameval.requireId(Gameval.INTERFACE, "adventure_guide_journey_main") }
    private val PATHS_INTERFACE by lazy { Gameval.requireId(Gameval.INTERFACE, "adventure_guide_paths") }

    private val content by lazy { AdventureGuideRows.load(Cache::dbRows) }
}

private const val GUIDE_TIMEOUT_MS = 5_000L
private const val GUIDE_POLL_MS = 50

/**
 * Opens the Adventure Guide's journey window from the achievement tracker, or the classic minimap's button, and waits
 * for it to show. False when neither is on screen or the window did not open.
 */
@JvmSynthetic
suspend fun Script.openAdventureGuide(): Boolean {
    if (AdventureGuide.isOpen) return true
    if (!AdventureGuide.clickOpen()) return false
    return awaitGuide { AdventureGuide.isOpen }
}

/** Shows [tier] in the journey window, opening it first, and waits until the window has switched. */
@JvmSynthetic
suspend fun Script.selectAdventureTier(tier: AdventureTier): Boolean {
    if (!openAdventureGuide()) return false
    if (AdventureGuide.selectedTier?.number == tier.number) return true
    if (!AdventureGuide.clickTier(tier)) return false
    return awaitGuide { AdventureGuide.selectedTier?.number == tier.number }
}

/** Picks [node] in the journey window, switching to its tier first, and waits until the game has selected it. */
@JvmSynthetic
suspend fun Script.selectAdventureNode(node: AdventureNode): Boolean {
    val tier = AdventureGuide.tierOf(node) ?: return false
    if (!selectAdventureTier(tier)) return false
    if (AdventureGuide.selectedNode?.row == node.row) return true
    val placed = tier.nodes.first { it.node.row == node.row }
    if (!AdventureGuide.clickNode(placed)) return false
    return awaitGuide { AdventureGuide.selectedNode?.row == node.row }
}

/** Closes the Adventure Guide and waits for it to go. */
@JvmSynthetic
suspend fun Script.closeAdventureGuide(): Boolean {
    if (!AdventureGuide.isOpen && !AdventureGuide.isPathsOpen) return true
    if (!AdventureGuide.clickClose()) return false
    return awaitGuide { !AdventureGuide.isOpen && !AdventureGuide.isPathsOpen }
}

private suspend fun Script.awaitGuide(done: () -> Boolean): Boolean {
    delay(180, 40)
    delayUntil(GUIDE_TIMEOUT_MS, GUIDE_POLL_MS, done)
    return done()
}

internal class AdventureGuideContent(
    val journeys: List<AdventureJourney>,
    val paths: Map<Int, AdventurePath>,
    val nodes: Map<Int, AdventureNode>,
)

/** Reads the guide's DB tables. Column numbers are the tables' own, which the cache names only by position. */
internal object AdventureGuideRows {
    private const val GOLDEN_PATH_KIND = 2
    private const val LINK_KIND = 0

    fun load(rows: (table: Int) -> List<DbRowType>): AdventureGuideContent {
        val table = { name: String -> rows(Gameval.requireId(Gameval.DBTABLE, name)) }
        val nodes = table("adventure_guide_node").associateBy({ it.id }, ::node)
        val paths = table("adventure_guide_path").associateBy({ it.id }) { path(it, nodes) }
        val tierRows = table("adventure_guide_tier").associateBy { it.id }
        val journeys = table("adventure_guide_journey").map { journey(it, tierRows, nodes) }
        return AdventureGuideContent(journeys, paths, nodes)
    }

    fun journey(row: DbRowType, tierRows: Map<Int, DbRowType>, nodes: Map<Int, AdventureNode>): AdventureJourney {
        val ids = row.column(2)?.let { c -> (0 until c.tupleCount).map { c.int(it) } }.orEmpty()
        val tiers = ids.mapNotNull { tierRows[it] }.mapIndexed { index, tier -> tier(tier, index + 1, nodes) }
        return AdventureJourney(row.id, row.string(1).orEmpty(), tiers)
    }

    fun tier(row: DbRowType, number: Int, nodes: Map<Int, AdventureNode>): AdventureTier {
        val layout = row.column(9)
        val tierNodes = (0 until (layout?.tupleCount ?: 0)).mapNotNull { t ->
            val kind = layout!!.int(t, 0)
            if (kind == LINK_KIND) return@mapNotNull null
            val node = nodes[layout.int(t, 7)] ?: return@mapNotNull null
            AdventureTierNode(node, kind == GOLDEN_PATH_KIND, layout.int(t, 1), layout.int(t, 2), t)
        }
        return AdventureTier(
            row = row.id,
            number = number,
            name = row.string(1).orEmpty(),
            rewardName = row.string(8, field = 7).orEmpty(),
            rewardDescription = row.string(8, field = 8).orEmpty(),
            nodes = tierNodes,
            goldenPathVar = row.int(2)?.let(::VarRef),
            completeVar = row.int(3)?.let(::VarRef),
        )
    }

    fun path(row: DbRowType, nodes: Map<Int, AdventureNode>): AdventurePath {
        val steps = row.column(9)
        val pathNodes = (0 until (steps?.tupleCount ?: 0)).mapNotNull { nodes[steps!!.int(it, 3)] }
        return AdventurePath(row.id, row.string(1).orEmpty(), pathNodes)
    }

    fun node(row: DbRowType): AdventureNode {
        val description = row.column(2)?.let { c -> (0 until c.types.size).joinToString("") { c.string(0, it) } }.orEmpty()
        return AdventureNode(
            row = row.id,
            name = row.string(1).orEmpty(),
            description = description,
            location = row.int(28)?.let(::Tile),
            achievement = row.int(9) ?: -1,
            quest = row.int(10) ?: -1,
            pathRow = row.int(8) ?: -1,
            criteria = criteria(row),
        )
    }

    private val UNCHECKED_COLUMNS = intArrayOf(6, 11, 12, 13, 14, 15, 18, 19, 22, 25, 26)

    fun criteria(row: DbRowType): List<NodeCriterion> = buildList {
        row.int(9)?.let { add(NodeCriterion.Achievement(it)) }
        row.int(10)?.let { add(NodeCriterion.Quest(it)) }
        row.int(16)?.let { add(NodeCriterion.VarAtLeast(VarRef(it), row.int(17) ?: 1)) }
        row.int(20)?.let { skill -> add(NodeCriterion.SkillLevel(skill, row.int(21) ?: 1)) }
        row.int(23)?.let { add(NodeCriterion.TotalLevel(it)) }
        row.int(24)?.let { count -> add(NodeCriterion.SkillsAtLevel(count, row.int(24, field = 1) ?: 1)) }
        if (UNCHECKED_COLUMNS.any { row.column(it) != null }) add(NodeCriterion.Unchecked)
    }
}

/** A var named the way the guide's tables pack it: varbits carry a 1 in the top byte, varps a 0. */
@JvmInline
internal value class VarRef(val packed: Int) {
    fun read(): Int? = when (packed ushr 24) {
        0 -> varps.getVar(packed and 0xFFFFFF)
        1 -> varps.getVarBit(packed and 0xFFFFFF)
        else -> null
    }
}

internal interface NodeCriterion {
    fun met(): Boolean?

    data class Achievement(val id: Int) : NodeCriterion {
        override fun met() = AchievementCheck.met(id)
    }

    data class Quest(val id: Int) : NodeCriterion {
        override fun met() = CacheQuests.completed(id)
    }

    data class VarAtLeast(val ref: VarRef, val value: Int) : NodeCriterion {
        override fun met() = ref.read()?.let { it >= value }
    }

    data class SkillLevel(val skill: Int, val level: Int) : NodeCriterion {
        override fun met() = Skill.byId(skill)?.let { getRealLevel(it) >= level }
    }

    data class TotalLevel(val level: Int) : NodeCriterion {
        override fun met() = Skill.ALL.sumOf { getRealLevel(it) } >= level
    }

    data class SkillsAtLevel(val count: Int, val level: Int) : NodeCriterion {
        override fun met() = Skill.ALL.count { getRealLevel(it) >= level } >= count
    }

    data object Unchecked : NodeCriterion {
        override fun met(): Boolean? = null
    }

    companion object {
        fun statusOf(criteria: List<NodeCriterion>): AdventureNodeStatus {
            if (criteria.isEmpty() || Unchecked in criteria) return AdventureNodeStatus.UNKNOWN
            var unknown = false
            for (criterion in criteria) {
                when (criterion.met()) {
                    false -> return AdventureNodeStatus.INCOMPLETE
                    null -> unknown = true
                    true -> Unit
                }
            }
            return if (unknown) AdventureNodeStatus.UNKNOWN else AdventureNodeStatus.COMPLETE
        }
    }
}

/**
 * Whether an achievement's requirements are met, from the requirement records its cache definition carries. Null when
 * it waits on something the definition cannot answer, such as a var compared to one exact value.
 */
internal object AchievementCheck {

    fun met(id: Int): Boolean? = Evaluation().met(id)

    /** One check, remembering each achievement it reaches, since many share the same nested achievements. */
    private class Evaluation {
        private val seen = HashMap<Int, Boolean?>()
        private val inProgress = HashSet<Int>()

        fun met(id: Int): Boolean? {
            if (id in seen) return seen[id]
            if (!inProgress.add(id)) return null
            val result = Cache.achievement(id)?.let(::met)
            inProgress.remove(id)
            seen[id] = result
            return result
        }

        private fun met(a: AchievementType): Boolean? {
            if (a.varpValueRequirements.orEmpty().isNotEmpty() || a.varbitValueRequirements.orEmpty().isNotEmpty() ||
                a.varpValueSubRequirements.orEmpty().isNotEmpty() || a.varbitValueSubRequirements.orEmpty().isNotEmpty()
            ) return null
            val plain = records(a.levelRequirements, a.varpRequirements, a.varbitRequirements, a.questRequirements, null)
            val sub = records(a.levelSubRequirements, a.varpSubRequirements, a.varbitSubRequirements, a.questSubRequirements, a.subAchievementLinks)
            if (plain.isEmpty() && sub.isEmpty()) return null
            val plainMet = groupsMet(plain, a.requirementGroupTargets, a.requirementGroups) ?: return null
            val subMet = groupsMet(sub, a.subRequirementGroupTargets, a.subRequirementGroups) ?: return null
            return plainMet && subMet
        }

        private fun records(
            levels: List<AchievementSkillRequirement>?,
            varpCounts: List<AchievementProgressRequirement>?,
            varbitCounts: List<AchievementProgressRequirement>?,
            quests: List<AchievementLink>?,
            achievements: List<AchievementLink>?,
        ): List<Record> = buildList {
            levels.orEmpty().forEach { r -> add(Record(r.group, r.met { skill -> Skill.byId(skill)?.let(::getRealLevel) ?: 0 })) }
            varpCounts.orEmpty().forEach { r -> add(Record(r.group, r.remaining { varps.getVar(it) } == 0)) }
            varbitCounts.orEmpty().forEach { r -> add(Record(r.group, r.remaining { varps.getVarBit(it) } == 0)) }
            quests.orEmpty().forEach { r -> add(Record(r.group, CacheQuests.completed(r.id))) }
            achievements.orEmpty().forEach { r -> add(Record(r.group, met(r.id))) }
        }
    }

    private class Record(val group: Int, val met: Boolean?)

    private fun groupsMet(records: List<Record>, targets: List<Int>?, groupsNeeded: Int): Boolean? {
        if (records.isEmpty()) return true
        val byGroup = records.groupBy { it.group }
        var metGroups = 0
        for ((group, members) in byGroup) {
            if (members.any { it.met == null }) return null
            val target = targets?.getOrNull(group)?.takeIf { it > 0 } ?: members.size
            if (members.count { it.met == true } >= target) metGroups++
        }
        val needed = if (groupsNeeded > 0) groupsNeeded else byGroup.size
        return metGroups >= needed
    }
}
