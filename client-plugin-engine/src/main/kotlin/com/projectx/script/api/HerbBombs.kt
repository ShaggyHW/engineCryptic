package com.projectx.script.api

import com.projectx.game.items.Item
import world.gregs.voidps.gameval.Gameval
import world.gregs.voidps.type.Tile

/**
 * The Herblore combat bombs. Throw hurls one at the NPC being fought; Use and then a tile throws it at that tile.
 * Improved-recipe bombs are made as the plain bomb, so one item covers every recipe level.
 */
enum class HerbBomb(val gamevalName: String) {
    VULNERABILITY("herb_vulnerability_bomb"),
    POISON("herb_poison_bomb"),
    STICKY("herb_freeze_bomb");

    val itemId: Int by lazy { Gameval.requireId(Gameval.OBJ, gamevalName) }

    /** How many of this bomb the backpack holds. */
    val count: Int get() = inventory.getItem(itemId)?.amount ?: 0
}

private const val THROW_OPTION = "Throw"

private val HerbBomb.item: Item? get() = inventory.getItem(itemId)

/**
 * Throws [bomb] at the NPC the player is fighting, with the bomb's Throw option. False when there is no bomb in the
 * backpack or no combat target. Wait on [HerbBomb.count] dropping to know it was thrown.
 */
fun throwBomb(bomb: HerbBomb): Boolean {
    if (!hasCombatTarget) return false
    return bomb.item?.click(THROW_OPTION) == true
}

/**
 * Throws [bomb] at [tile]: Use on the bomb, then a click on the tile. Any absolute tile works, an instance's
 * included; measure instance tiles from an [InstanceAnchor]. False when there is no bomb in the backpack, or the tile
 * is on another floor or more than [Item.TILE_REACH] tiles away.
 */
fun throwBombAt(bomb: HerbBomb, tile: Tile): Boolean = bomb.item?.useOn(tile) == true

/** [throwBombAt] for callers with coordinates rather than a [Tile], such as Java scripts. */
fun throwBombAt(bomb: HerbBomb, x: Int, y: Int, plane: Int): Boolean = throwBombAt(bomb, Tile.of(x, y, plane))

/** Throws a Sticky bomb at [tile], binding enemies that stand in its area; see [throwBombAt]. */
fun throwStickyBomb(tile: Tile): Boolean = throwBombAt(HerbBomb.STICKY, tile)

/** [throwStickyBomb] for callers with coordinates rather than a [Tile], such as Java scripts. */
fun throwStickyBomb(x: Int, y: Int, plane: Int): Boolean = throwBombAt(HerbBomb.STICKY, x, y, plane)

/** Throws a Sticky bomb at the NPC the player is fighting; see [throwBomb]. */
fun throwStickyBomb(): Boolean = throwBomb(HerbBomb.STICKY)
