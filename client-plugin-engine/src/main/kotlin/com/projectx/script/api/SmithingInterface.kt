package com.projectx.script.api

import world.gregs.voidps.cache.Cache
import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.interfaces.IFSlot
import com.projectx.script.Script
import com.projectx.util.gaussian
import world.gregs.voidps.gameval.Gameval

object Smithing {
    const val INTERFACE = 37
    const val ITEM_NAME = 177
    const val MAKE_BUTTON = 137
    @Deprecated("This is the ingredients panel, not the item list. Use Smithing.items() and Smithing.metals().")
    const val ITEM_LIST = 162
    const val QUANTITY_COUNTER = 171
    const val QUANTITY_SELECT = 172
    const val QUANTITY_MIN = 1

    const val BASE_OBJECT_VARP = 8333
    const val MATERIAL_DBROW_VARP = 8332
    @Deprecated("This varp is the material shown, not a metal category.", ReplaceWith("Smithing.MATERIAL_SHOWN_VARP"))
    const val METAL_CATEGORY_VARP = 8331
    const val MATERIAL_SHOWN_VARP = 8331
    const val TIER_VARBIT = 43239
    const val QUANTITY_VARP = 8336

    const val METAL_BANK_INV = 858
    val metalBank get() = Bootstrap.client.inventoryManager[METAL_BANK_INV]

    val TIER_BUTTON = linkedMapOf(
        0 to "base", 1 to "1", 2 to "2", 3 to "3", 4 to "4", 5 to "5", 50 to "burial",
    ).mapValuesTo(linkedMapOf()) { (_, upgrade) -> Gameval.requireComponentHash("ms_smithing_makex:info_upgrade_${upgrade}_click") and 0xFFFF }

    val isOpen get() = interfaces.isOpen(INTERFACE)
    val baseObjectId get() = varps.getVar(BASE_OBJECT_VARP)
    val tier get() = varps.getVarBit(TIER_VARBIT)
    val quantity get() = varps.getVar(QUANTITY_VARP)
    val selectedName get() = interfaces.getComponent(INTERFACE, ITEM_NAME)?.text ?: ""

    fun tierAvailable(t: Int) =
        TIER_BUTTON[t]?.let { interfaces.getComponent(INTERFACE, it) != null } == true

    @Deprecated("This read the ingredients panel. Use Smithing.items().")
    @Suppress("DEPRECATION")
    fun listRows() = interfaces.getComponent(INTERFACE, ITEM_LIST)?.slotChildren.orEmpty()

    /** The metals down the left of the smithing window, one per bar or material. */
    fun metals(): List<SmithingOption> = options(metalSections)

    /** The items the selected metal can make. */
    fun items(): List<SmithingOption> = options(itemSections)

    private const val UNAVAILABLE = 13987
    private const val UNAVAILABLE_SELECTED = 13989
    private const val MAX_ITEM_ID = 200_000

    private val metalSections by lazy { listOf("", "_1", "_2", "_3", "_4").map(::accordionSection) }
    private val itemSections by lazy { listOf("_5", "_6", "_7", "_8", "_9").map(::accordionSection) }

    private fun accordionSection(suffix: String) =
        Gameval.requireComponentHash("ms_smithing_makex:accordion_content_layer$suffix") and 0xFFFF

    // Each icon sits on a background one slot before it, whose graphic marks it unavailable.
    private fun options(sections: List<Int>): List<SmithingOption> = sections.flatMap { component ->
        val children = interfaces.getComponent(INTERFACE, component)?.slotChildren.orEmpty()
        val backgrounds = children.filter { it.slotId >= 0 }.associate { it.slotId to it.graphicId }
        children.filter { it.slotId > 0 && it.itemId in 1 until MAX_ITEM_ID }.map { icon ->
            val background = backgrounds[icon.slotId - 1]
            SmithingOption(component, icon.slotId, icon.itemId, background != UNAVAILABLE && background != UNAVAILABLE_SELECTED)
        }
    }

    val quantityMax get() = (interfaces.getComponent(INTERFACE, QUANTITY_SELECT)?.slotChildren?.size ?: 0) + QUANTITY_MIN - 1
}

/** One metal or item icon in the smithing window. [available] is false when the level or materials are missing. */
class SmithingOption(val component: Int, val slot: Int, val itemId: Int, val available: Boolean) {
    val name: String get() = Cache.obj(itemId)?.name ?: ""
    fun click(): Boolean = IFSlot(Smithing.INTERFACE, component, slot).click(1)
}

/**
 * Retries because selecting a tier rebuilds and resets the slider. Returns the committed quantity
 * (>=1 once it lands).
 */
@JvmSynthetic
suspend fun Script.smithSetQuantity(target: Int): Int {
    if (!Smithing.isOpen) return 0
    val clamped = target.coerceAtLeast(Smithing.QUANTITY_MIN)
    if (Smithing.quantity == clamped) return clamped
    makeXReaction()
    repeat(4) {
        if (!Smithing.isOpen) return 0
        buildMakeCounterEntries(Smithing.INTERFACE, Smithing.QUANTITY_SELECT, clamped)
        delay(650, 200)
        setMakeCounter(Smithing.INTERFACE, Smithing.QUANTITY_COUNTER, Smithing.QUANTITY_SELECT, Smithing.QUANTITY_MIN, clamped, clamped)
        delayUntil(1500) { Smithing.quantity == clamped }
        if (Smithing.quantity == clamped) return clamped
        delay(400, 150)
    }
    return Smithing.quantity
}

const val UNFINISHED_SMITHING_ITEM = 47068

@JvmSynthetic
suspend fun Script.smithSelectTier(target: Int): Boolean {
    if (!Smithing.isOpen) return false
    if (Smithing.tier == target) return true
    val comp = Smithing.TIER_BUTTON[target] ?: return false
    if (interfaces.getComponent(Smithing.INTERFACE, comp) == null) return false
    makeXReaction()
    IFSlot(Smithing.INTERFACE, comp, -1).click(1)
    delayUntil(2500) { Smithing.tier == target }
    return Smithing.tier == target
}

@JvmSynthetic
suspend fun Script.smithSelectItem(match: (String) -> Boolean): Boolean {
    if (!Smithing.isOpen) return false
    if (match(Smithing.selectedName)) return true
    val item = Smithing.items().firstOrNull { it.available && match(it.name) } ?: return false
    return smithPick(item) { match(Smithing.selectedName) }
}

/**
 * Opens [barId]'s metal if [productId] is not already listed, then selects [productId]. Works by item id, so it
 * is not fooled by two items sharing a name across metals. False if the metal or item is missing or unavailable.
 */
@JvmSynthetic
suspend fun Script.smithSelect(barId: Int, productId: Int): Boolean {
    if (!Smithing.isOpen) return false
    if (Smithing.baseObjectId == productId) return true
    if (Smithing.items().none { it.itemId == productId }) {
        val metal = Smithing.metals().firstOrNull { it.itemId == barId && it.available } ?: return false
        makeXReaction(520, 300)
        if (!metal.click()) return false
        delayUntil(gaussian(2600L, 250_000L)) { Smithing.items().any { it.itemId == productId } }
    }
    val item = Smithing.items().firstOrNull { it.itemId == productId && it.available } ?: return false
    return smithPick(item) { Smithing.baseObjectId == productId }
}

private suspend fun Script.smithPick(option: SmithingOption, selected: () -> Boolean): Boolean {
    makeXReaction(520, 300)
    if (!option.click()) return false
    delayUntil(gaussian(2600L, 250_000L)) { selected() }
    return selected()
}

@JvmSynthetic
suspend fun Script.smithMake(): Boolean {
    if (!Smithing.isOpen) return false
    val before = inventory.count(UNFINISHED_SMITHING_ITEM)
    makeXReaction(700, 450)
    IFSlot(Smithing.INTERFACE, Smithing.MAKE_BUTTON, -1).click(1)
    delayUntil(6000) { inventory.count(UNFINISHED_SMITHING_ITEM) > before || !Smithing.isOpen }
    return inventory.count(UNFINISHED_SMITHING_ITEM) > before
}

fun smithSelectedDisplay(): String {
    val base = Smithing.baseObjectId
    val name = if (base > 0) Cache.obj(base)?.name ?: "?" else Smithing.selectedName
    val suffix = when (val t = Smithing.tier) {
        0 -> ""; 50 -> " (Burial)"; else -> " +$t"
    }
    return "$name$suffix"
}

fun smithBarsAvailable(barItem: Int): Int {
    if (barItem <= 0) return 0
    val manager = Bootstrap.client.inventoryManager
    return if (manager.exists(Smithing.METAL_BANK_INV)) manager[Smithing.METAL_BANK_INV].count(barItem) else 0
}

@JvmOverloads
fun smithBatchSize(barItem: Int, cumulativeBars: Int, cap: Int = 20): Int {
    if (cumulativeBars <= 0) return 0
    return minOf(cap, smithBarsAvailable(barItem) / cumulativeBars)
}
