package com.projectx.traversal.pathing

import com.google.gson.JsonElement
import com.projectx.script.api.BankLocation
import com.projectx.traversal.nodes.ItemVariants
import world.gregs.voidps.gameval.Gameval
import world.gregs.voidps.type.Tile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Disk of returning's origin gates, as sent with every request, and the item variants the routes rely on. */
class OriginGatesTest {

    private fun areas(gate: JsonElement) = gate.asJsonObject.getAsJsonArray("areas").map { a -> a.asJsonArray.map { it.asInt } }

    @Test
    fun `two gates, the flagged banks and the return spot, and the two places the way back works`() {
        val gates = OriginGates.json()
        assertEquals(2, gates.size())
        assertEquals(OriginGates.DISC_KEY, gates[0].asJsonObject.get("key").asString)
        assertEquals(OriginGates.DISC_BACK_KEY, gates[1].asJsonObject.get("key").asString)
        val menu = areas(gates[0])
        val flagged = BankLocation.entries.count { it.canUseDiscOfReturning }
        assertEquals(flagged + 1, menu.size)
        assertEquals(listOf(2980, 9804, 2985, 9807, 0), menu.last())
        assertTrue(listOf(2199, 3363, 2206, 3370, 1) in menu)
        assertFalse(listOf(5032, 9640, 5034, 9642, 0) in menu, "Yeti Town is not flagged")
        assertEquals(listOf(listOf(1094, 5388, 1279, 5427, 1), listOf(1046, 5535, 1067, 5556, 1)), areas(gates[1]))
    }

    @Test
    fun `every request carries the gates`() {
        val body = NavRequest(Tile.of(3200, 3200, 0), Tile.of(3210, 3210, 0), listOf("coins" to 1)).toJsonObject()
        val profile = body.getAsJsonObject("profile")
        assertEquals(1, profile.getAsJsonArray("requirements").size())
        assertEquals(2, profile.getAsJsonArray("originGates").size())
        assertTrue(body.toString().contains("[2980,9804,2985,9807,0]"), "the corners go as integers")
    }

    @Test
    fun `where the disk works`() {
        assertTrue(OriginGates.discUsableAt(Tile.of(2203, 3367, 1)))
        assertTrue(OriginGates.discUsableAt(Tile.of(2982, 9804, 0)))
        assertTrue(OriginGates.discUsableAt(Tile.of(2985, 9807, 0)))
        assertFalse(OriginGates.discUsableAt(Tile.of(2984, 9808, 0)))
        assertTrue(OriginGates.discUsableAt(Tile.of(1180, 5405, 1)))
        assertTrue(OriginGates.discUsableAt(Tile.of(1065, 5544, 1)))
        assertFalse(OriginGates.discUsableAt(Tile.of(3222, 3218, 0)))
        assertFalse(OriginGates.discUsableAt(Tile.of(5033, 9641, 0)))
        assertFalse(OriginGates.discUsableAt(Tile.of(2203, 3367, 0)))
        assertFalse(OriginGates.discUsableAt(null))
    }

    @Test
    fun `the approach finishes on the nearest tile where the disk works`() {
        assertEquals(Tile.of(2276, 3312, 1), OriginGates.nearestDiscTile(Tile.of(2276, 3313, 1), 6))
        assertEquals(Tile.of(2203, 3367, 1), OriginGates.nearestDiscTile(Tile.of(2203, 3367, 1), 6))
        assertNull(OriginGates.nearestDiscTile(Tile.of(3222, 3218, 0), 6))
        assertNull(OriginGates.nearestDiscTile(Tile.of(2276, 3313, 0), 6))
    }

    @Test
    fun `every arm guards tier is the same item for a route`() {
        val tiers = (0..3).map { Gameval.requireId(Gameval.OBJ, "trail17_gloves_tier$it") }
        assertEquals(listOf(42103, 42104, 42105, 42106), tiers)
        for (tier in tiers) assertTrue(ItemVariants.matches(42106, tier))
        assertFalse(ItemVariants.matches(42106, 995))
        assertTrue(ItemVariants.matches(995, 995))
        assertEquals(listOf(995), ItemVariants.of(995).toList())
    }
}
