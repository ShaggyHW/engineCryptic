package com.projectx.game.collision

import com.projectx.game.collision.CollisionGrid.Companion.SQ
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.ClientCacheDirs
import java.io.File
import java.util.ArrayDeque

internal data class NavpathTile(val x: Int, val y: Int, val plane: Int, val walkMask: Int) {
    val regionId: Int get() = ((x shr 6) shl 8) or (y shr 6)
}

/**
 * The rows navpath's map holds for the walkable area reachable from a tile, from the game cache's collision: the grid
 * and step rules the engine walks on, whose move bits are navpath's direction bits in the same order.
 */
internal object NavpathTiles {
    private val DX = intArrayOf(-1, 0, 1, 0, -1, -1, 1, 1)
    private val DY = intArrayOf(0, -1, 0, 1, 1, -1, -1, 1)

    fun reachableFrom(seedX: Int, seedY: Int, plane: Int, radiusSquares: Int = 2): List<NavpathTile> {
        val squares = radiusSquares * 2 + 1
        val firstX = (seedX shr 6) - radiusSquares
        val firstY = (seedY shr 6) - radiusSquares
        val grid = CollisionGrid(squares * SQ)
        grid.reset(firstX * SQ, firstY * SQ)
        val loaded = (0 until squares * squares).map { CacheStaticWorld.square(firstX + it % squares, firstY + it / squares) }
        for ((i, square) in loaded.withIndex()) grid.applyTerrain(firstX + i % squares, firstY + i / squares, square?.terrain)
        for (square in loaded) square?.let { grid.stampLocs(it.locs) }
        grid.deriveMasks()

        val dim = grid.dim
        val masks = grid.masks[plane]
        val seen = BooleanArray(dim * dim)
        val start = (seedY - grid.originY) * dim + (seedX - grid.originX)
        check(masks[start].toInt() != 0) { "($seedX, $seedY, $plane) has no step out of it" }
        val queue = ArrayDeque<Int>().apply { add(start) }
        seen[start] = true
        val tiles = ArrayList<NavpathTile>()
        while (queue.isNotEmpty()) {
            val cell = queue.poll()
            val lx = cell % dim
            val ly = cell / dim
            val mask = masks[cell].toInt() and 0xFF
            tiles += NavpathTile(grid.originX + lx, grid.originY + ly, plane, mask)
            for (d in 0 until 8) {
                if (mask and (1 shl d) == 0) continue
                val next = (ly + DY[d]) * dim + lx + DX[d]
                if (!seen[next]) {
                    seen[next] = true
                    queue.add(next)
                }
            }
        }
        return tiles.sortedWith(compareBy({ it.x }, { it.y }))
    }

    fun openClientCache() {
        val dir = checkNotNull(ClientCacheDirs.resolve()) { "no game cache on this machine" }
        Cache.init(dir, readOnly = true)
    }

    /** `seedX seedY plane out.csv`: writes the rows reachable from the seed, in the map's column order. */
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 4) { "usage: seedX seedY plane out.csv" }
        openClientCache()
        val tiles = reachableFrom(args[0].toInt(), args[1].toInt(), args[2].toInt())
        File(args[3]).apply { parentFile?.mkdirs() }.printWriter().use { out ->
            out.println("x,y,plane,walk_mask,RegionID")
            for (t in tiles) out.println("${t.x},${t.y},${t.plane},${t.walkMask},${t.regionId}")
        }
        println("${tiles.size} tiles reachable from (${args[0]}, ${args[1]}, ${args[2]}) -> ${args[3]}")
    }
}
