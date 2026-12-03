package com.projectx.script.api

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.items.Item
import com.projectx.util.FeatureIds
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.type.data.VarBitType
import world.gregs.voidps.gameval.Gameval

/** A stack of one rune held in a rune pouch or the Necromancy nexus. */
data class PouchRune(val id: Int, val amount: Int) {
    val name: String
        get() = Cache.obj(id)?.name ?: "null"
}

/**
 * The runes inside rune pouches and the Necromancy nexus. Every rune pouch (small, large, grasping, Nature's, and each
 * colour of them) keeps its runes on the pouch itself, so two pouches in the backpack are read apart. The nexus keeps
 * its Necromancy runes in an inventory of its own.
 */
object RunePouch {
    private const val MAX_SLOTS = 4

    private class Ids(
        val sizeParam: Int,
        val runeTable: Int,
        val types: List<VarBitType>,
        val amounts: List<VarBitType>,
        val nexus: Int,
    )

    private val ids = FeatureIds("RunePouch") {
        Ids(
            sizeParam = Gameval.requireId(Gameval.PARAM, "pvpwild_runepouch_size"),
            runeTable = Gameval.requireId(Gameval.ENUM, "pvpwild_int_to_rune"),
            types = (1..MAX_SLOTS).map { requireNotNull(Cache.objectVarbit("pvpwild_runetype$it")) { "no pvpwild_runetype$it" } },
            amounts = (1..MAX_SLOTS).map { requireNotNull(Cache.objectVarbit("pvpwild_rune_amount$it")) { "no pvpwild_rune_amount$it" } },
            nexus = Gameval.requireId(Gameval.INV, "necromancy_nexus"),
        )
    }

    /** How many kinds of rune [item] holds (2, 3 or 4), or 0 when it is not a rune pouch. */
    @JvmStatic
    fun size(item: Item): Int {
        val known = ids.get() ?: return 0
        return Cache.obj(item.id)?.params?.get(known.sizeParam) as? Int ?: 0
    }

    @JvmStatic
    fun isPouch(item: Item): Boolean = size(item) > 0

    /** The runes in [item], one per filled slot; empty when it is not a rune pouch or holds nothing. */
    @JvmStatic
    fun contents(item: Item): List<PouchRune> {
        val known = ids.get() ?: return emptyList()
        val slots = size(item).coerceAtMost(MAX_SLOTS)
        if (slots <= 0) return emptyList()
        val vars = item.varDomain ?: return emptyList()
        val table = Cache.enum(known.runeTable)?.values ?: return emptyList()
        return (0 until slots).mapNotNull { slot ->
            val type = known.types[slot].let { it.getValue(vars.getVar(it.baseVar)) }
            val amount = known.amounts[slot].let { it.getValue(vars.getVar(it.baseVar)) }
            val rune = table[type] as? Int ?: return@mapNotNull null
            PouchRune(rune, amount).takeIf { amount > 0 }
        }
    }

    /** Every rune pouch in the backpack. */
    @JvmStatic
    fun pouches(): List<Item> = inventory.filter(::isPouch)

    /** The runes in all the backpack's pouches together, one entry per rune. */
    @JvmStatic
    fun carried(): List<PouchRune> = combine(pouches().flatMap(::contents))

    /** How many of the rune with obj id [runeId] the backpack's pouches hold together. */
    @JvmStatic
    fun count(runeId: Int): Int = pouches().sumOf { pouch -> contents(pouch).filter { it.id == runeId }.sumOf { it.amount } }

    /** How many of the rune called [name] (as the game names it, e.g. "Fire rune") the backpack's pouches hold. */
    @JvmStatic
    fun count(name: String): Int = carried().filter { it.name.equals(name, ignoreCase = true) }.sumOf { it.amount }

    /** The Necromancy runes stored in the nexus; empty until the game has sent them. */
    @JvmStatic
    fun nexus(): List<PouchRune> {
        val known = ids.get() ?: return emptyList()
        if (!Bootstrap.client.inventoryManager.exists(known.nexus)) return emptyList()
        return combine(Bootstrap.client.inventoryManager[known.nexus].filter { it.id > 0 && it.amount > 0 }.map { PouchRune(it.id, it.amount) })
    }

    /** How many of the rune with obj id [runeId] the nexus holds. */
    @JvmStatic
    fun nexusCount(runeId: Int): Int = nexus().filter { it.id == runeId }.sumOf { it.amount }

    private fun combine(runes: List<PouchRune>): List<PouchRune> =
        runes.groupBy { it.id }.map { (id, stacks) -> PouchRune(id, stacks.sumOf { it.amount }) }
}

/** The runes in this rune pouch; empty when it is not one. */
fun Item.pouchRunes(): List<PouchRune> = RunePouch.contents(this)
