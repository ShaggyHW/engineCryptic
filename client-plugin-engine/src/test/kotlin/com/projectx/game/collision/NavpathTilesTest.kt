package com.projectx.game.collision

import com.projectx.testsupport.RepositoryFiles
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import world.gregs.voidps.cache.ClientCacheDirs
import java.io.File
import java.sql.DriverManager
import kotlin.test.assertEquals

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NavpathTilesTest {
    private val upstreamMap = File(RepositoryFiles.root, "navpath/worldReachableTiles.db")

    @BeforeAll
    fun openCache() {
        assumeTrue(ClientCacheDirs.resolve() != null, "no game cache on this machine")
        NavpathTiles.openClientCache()
    }

    @Test
    fun `an area upstream maps comes out exactly as upstream has it`() {
        val ours = NavpathTiles.reachableFrom(3294, 10140, 0)
        val upstream = upstreamRows(ours.minOf { it.x }, ours.maxOf { it.x }, ours.minOf { it.y }, ours.maxOf { it.y })
        assertEquals(upstream, ours.toSet())
    }

    @Test
    fun `the TzekHaar Front we add still matches the game cache`() {
        val added = File(RepositoryFiles.root, "navpath/added/tzekhaar-front.csv").readLines().drop(1).map { line ->
            val (x, y, plane, mask) = line.split(',').map(String::toInt)
            NavpathTile(x, y, plane, mask)
        }
        assertEquals(added.toSet(), NavpathTiles.reachableFrom(992, 394, 0).toSet())
    }

    private fun upstreamRows(minX: Int, maxX: Int, minY: Int, maxY: Int): Set<NavpathTile> =
        DriverManager.getConnection("jdbc:sqlite:file:${upstreamMap.absolutePath}?immutable=1").use { db ->
            db.prepareStatement("SELECT x, y, plane, walk_mask FROM tiles WHERE plane = 0 AND x BETWEEN ? AND ? AND y BETWEEN ? AND ?").use { q ->
                q.setInt(1, minX)
                q.setInt(2, maxX)
                q.setInt(3, minY)
                q.setInt(4, maxY)
                q.executeQuery().use { rows ->
                    generateSequence { if (rows.next()) NavpathTile(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4)) else null }.toSet()
                }
            }
        }
}
