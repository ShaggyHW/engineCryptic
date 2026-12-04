package com.projectx.script.api

import com.projectx.game.collision.NavpathTiles
import com.projectx.pathfinder.RebuildRegionMap
import com.projectx.pathfinder.WorldCollision
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.ClientCacheDirs
import java.util.HexFormat
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TileFlagsTest {
    @BeforeAll
    fun openCache() {
        assumeTrue(ClientCacheDirs.resolve() != null, "no game cache on this machine")
        NavpathTiles.openClientCache()
    }

    @AfterTest
    fun leaveInstance() {
        WorldCollision.inDynamic = false
        RebuildRegionMap.clear()
    }

    @Test
    fun `an overworld tile reads its map square's settings byte`() {
        val squareX = 50
        val squareY = 50
        val square = checkNotNull(Cache.mapSquare((squareX shl 8) or squareY))
        var flagged = 0
        for (plane in 0 until 4) for (x in 0 until 64) for (y in 0 until 64) {
            val expected = square.surface.flags[plane][x][y]
            if (expected != 0) flagged++
            assertEquals(expected, tileFlags(squareX * 64 + x, squareY * 64 + y, plane), "tile ($x, $y, $plane) of the square")
        }
        assertTrue(flagged > 0, "the square has flagged tiles to compare")
    }

    @Test
    fun `an instance tile reads the zone it was copied from, turned as the instance turns it`() {
        RebuildRegionMap.decode(fixture("instance-layout-951.txt"))
        WorldCollision.inDynamic = true
        var unturned = 0
        var turned = 0
        for (plane in 0 until 4) for (zoneX in 1568 until 1568 + 24) for (zoneY in 192 until 192 + 24) {
            val source = RebuildRegionMap.entryOf(zoneX, zoneY, plane) as? RebuildRegionMap.Source ?: continue
            val square = Cache.mapSquare((source.sourceMapSquareX shl 8) or source.sourceMapSquareY) ?: continue
            val copied = List(64) { tileFlags(zoneX * 8 + it / 8, zoneY * 8 + it % 8, plane) }
            val original = List(64) {
                square.surface.flags[source.level][source.sourceLocalZoneX * 8 + it / 8][source.sourceLocalZoneY * 8 + it % 8]
            }
            if (source.rotation == 0) {
                assertEquals(original, copied, "zone ($zoneX, $zoneY, $plane)")
                unturned++
            } else {
                assertEquals(original.sorted(), copied.sorted(), "zone ($zoneX, $zoneY, $plane) holds the same tiles, turned")
                if (original.toSet().size > 1) turned++
            }
        }
        assertTrue(unturned > 0 && turned > 0, "the fixture has both plain and turned zones with mixed flags ($unturned, $turned)")
    }

    private fun fixture(name: String): ByteArray =
        HexFormat.of().parseHex(javaClass.getResource("/packets/$name")!!.readText().trim())
}
