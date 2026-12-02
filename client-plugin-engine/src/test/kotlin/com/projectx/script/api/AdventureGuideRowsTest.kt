package com.projectx.script.api

import world.gregs.voidps.cache.type.data.DbColumnValues
import world.gregs.voidps.cache.type.data.DbRowType
import world.gregs.voidps.type.Tile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdventureGuideRowsTest {
    private val int = 0
    private val string = 36

    private fun row(id: Int, vararg columns: Pair<Int, DbColumnValues>) =
        DbRowType(id = id, columns = columns.toMap(), columnCount = 32)

    private fun ints(vararg values: Int) = DbColumnValues(intArrayOf(int), values.toList())

    private fun text(vararg parts: String) = DbColumnValues(IntArray(parts.size) { string }, parts.toList())

    private fun tuples(width: Int, vararg values: Int) = DbColumnValues(IntArray(width) { int }, values.toList())

    private val smelt = row(
        13471,
        1 to text("Smelt a Bronze Bar"),
        2 to text("Smelt a bronze bar.", "<br>At a furnace."),
        9 to ints(5234),
        28 to ints(52874424),
    )

    @Test
    fun `a node reads its name, joined description, achievement and location`() {
        val node = AdventureGuideRows.node(smelt)
        assertEquals("Smelt a Bronze Bar", node.name)
        assertEquals("Smelt a bronze bar.<br>At a furnace.", node.description)
        assertEquals(5234, node.achievement)
        assertEquals(-1, node.quest)
        assertEquals(Tile(3227, 3256, 0), node.location)
        assertNull(node.path)
    }

    @Test
    fun `a node names what completes it`() {
        val levels = row(7849, 1 to text("Reach level 12 Attack"), 20 to ints(0), 21 to ints(12))
        assertEquals(listOf(NodeCriterion.SkillLevel(0, 12)), AdventureGuideRows.criteria(levels))

        val tutorial = row(13339, 16 to ints(16817133), 17 to ints(98))
        assertEquals(listOf(NodeCriterion.VarAtLeast(VarRef(16817133), 98)), AdventureGuideRows.criteria(tutorial))

        val manySkills = row(20640, 24 to tuples(2, 10, 99))
        assertEquals(listOf(NodeCriterion.SkillsAtLevel(10, 99)), AdventureGuideRows.criteria(manySkills))

        val boss = row(20807, 1 to text("Defeat the Giant Mole"), 11 to ints(28648))
        assertEquals(listOf(NodeCriterion.Unchecked), AdventureGuideRows.criteria(boss))
    }

    @Test
    fun `a tier keeps its laid out nodes in order and drops the connector cells`() {
        val nodes = listOf(13339, 13340, 13451).associateWith { AdventureGuideRows.node(row(it, 1 to text("n$it"))) }
        val tier = row(
            6388,
            1 to text("First Steps"),
            8 to DbColumnValues(intArrayOf(int, int, int, int, int, int, 23, string, string), listOf(3, 1, 2, 5, 0, 0, 9966, "Tools", "Useful tools.")),
            9 to tuples(
                8,
                2, 0, 0, 2, 0, 0, 0, 13339,
                2, 0, 1, 2, 2, 1, 1, 13340,
                0, 0, 2, 2, 2, 1, 1, 13340,
                1, -1, 1, 0, 0, 0, 1, 13451,
            ),
        )
        val parsed = AdventureGuideRows.tier(tier, 1, nodes)
        assertEquals("Tier 1: First Steps", parsed.toString())
        assertEquals("Tools", parsed.rewardName)
        assertEquals(listOf(13339, 13340, 13451), parsed.nodes.map { it.node.row })
        assertEquals(listOf(0, 1, 3), parsed.nodes.map { it.layoutIndex })
        assertEquals(listOf(13339, 13340), parsed.goldenPath.map { it.row })
        assertEquals(-1 to 1, parsed.nodes.last().let { it.column to it.row })
    }

    @Test
    fun `a path lists its nodes in order`() {
        val nodes = listOf(13469, 13470).associateWith { AdventureGuideRows.node(row(it, 1 to text("n$it"))) }
        val path = row(13468, 1 to text("Becoming a Blacksmith"), 9 to tuples(4, 0, 3157, 3276, 13469, 0, 6413, 2878, 13470))
        assertEquals(listOf(13469, 13470), AdventureGuideRows.path(path, nodes).nodes.map { it.row })
    }

    @Test
    fun `a node is complete only when every check it names passes`() {
        val done = object : NodeCriterion { override fun met() = true }
        val notDone = object : NodeCriterion { override fun met() = false }
        val cannotTell = object : NodeCriterion { override fun met(): Boolean? = null }
        assertEquals(AdventureNodeStatus.COMPLETE, NodeCriterion.statusOf(listOf(done, done)))
        assertEquals(AdventureNodeStatus.INCOMPLETE, NodeCriterion.statusOf(listOf(done, notDone)))
        assertEquals(AdventureNodeStatus.INCOMPLETE, NodeCriterion.statusOf(listOf(cannotTell, notDone)))
        assertEquals(AdventureNodeStatus.UNKNOWN, NodeCriterion.statusOf(listOf(done, cannotTell)))
        assertEquals(AdventureNodeStatus.UNKNOWN, NodeCriterion.statusOf(listOf(done, NodeCriterion.Unchecked)))
        assertEquals(AdventureNodeStatus.UNKNOWN, NodeCriterion.statusOf(emptyList()))
    }

    @Test
    fun `packed var references say which kind of var they name`() {
        assertTrue(VarRef(16817133).packed ushr 24 == 1)
        assertEquals(39917, VarRef(16817133).packed and 0xFFFFFF)
        assertEquals(1297, VarRef(1297).packed and 0xFFFFFF)
    }
}
