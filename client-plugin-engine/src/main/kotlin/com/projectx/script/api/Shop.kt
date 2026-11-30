package com.projectx.script.api

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.interfaces.IFSlot
import com.projectx.game.nxt.inventories.Inventory
import com.projectx.script.Script
import com.projectx.util.gaussian
import world.gregs.voidps.gameval.Gameval

/** How many one shop click trades. The Buy tab offers 1, 5, 10 and All; the Sell tab every one of them. */
enum class ShopAmount(private val label: String) {
    ONE("1"),
    FIVE("5"),
    TEN("10"),
    FIFTY("50"),
    FIVE_HUNDRED("500"),

    /** Buying, as many as the backpack has room for; selling, every one carried. */
    ALL("All");

    val buyOption: String get() = "Buy $label"
    val sellOption: String get() = "Sell $label"
}

/**
 * A shop's trade window. Its Buy tab lists the shop's stock, its Sell tab the backpack; both trade straight from
 * a row's right-click options, with no confirmation. Selling a noted item puts unnoted copies into the stock.
 */
object Shop {
    private val SELL_TAB by lazy { Gameval.requireComponentId("shop_main:sell_tab_active_layer") }
    private val BUY_TAB by lazy { Gameval.requireComponentId("shop_main:buy_tab_active_layer") }
    private val STOCK_VARP by lazy { Gameval.requireId(Gameval.VAR_PLAYER, "shop") }

    @JvmStatic
    val interfaceId: Int get() = SHOP_INTERFACE

    @JvmStatic
    val isOpen: Boolean
        get() = interfaces.isOpen(interfaceId)

    /** The open shop's stock, each item clickable through its row. Items sold out stay listed with amount 0. */
    @JvmStatic
    val stock: Inventory
        get() = Bootstrap.client.inventoryManager.getWithInterface(varps.getVar(STOCK_VARP), SHOP_INTERFACE, SHOP_ROWS)

    /** How many of [itemId] the open shop has in stock. */
    @JvmStatic
    fun stockOf(itemId: Int): Int = if (isOpen) stock.count(itemId) else 0

    /** How many of the item named [name] the open shop has in stock. */
    @JvmStatic
    fun stockOf(name: String): Int = if (isOpen) stock.count(name) else 0

    @JvmStatic
    val isSellTabShowing: Boolean
        get() = isOpen && rowOps().any { it.startsWith("Sell ") }

    @JvmStatic
    val isBuyTabShowing: Boolean
        get() = isOpen && rowOps().any { it.startsWith("Buy ") }

    @JvmStatic
    fun showSellTab(): Boolean = isSellTabShowing || (isOpen && IFSlot(interfaceId, SELL_TAB).click(1))

    @JvmStatic
    fun showBuyTab(): Boolean = isBuyTabShowing || (isOpen && IFSlot(interfaceId, BUY_TAB).click(1))

    private fun rowOps(): List<String> =
        interfaces.getComponent(interfaceId, SHOP_ROWS)?.createdChildren?.firstOrNull { it.ops.isNotEmpty() }?.ops.orEmpty()
}

private val ROWS_HASH by lazy { Gameval.requireComponentHash("shop_main:list_background") }
private val SHOP_INTERFACE get() = ROWS_HASH ushr 16
private val SHOP_ROWS get() = ROWS_HASH and 0xFFFF

private fun shopRow(slot: Int) = IFSlot(SHOP_INTERFACE, SHOP_ROWS, slot)

/** Trades with the nearest [npcName], counters included; true once the shop window is open. */
@JvmSynthetic
suspend fun Script.openShop(npcName: String): Boolean {
    if (Shop.isOpen) return true
    if (!interactClosestNPC(npcName, "Trade")) return false
    waitThenDelayUntil(gaussian(200L, 2_500L), gaussian(6000L, 640_000L)) { Shop.isOpen }
    return Shop.isOpen
}

/** Buys [amount] of [itemId] from the open shop's stock; true once the backpack holds more of it. */
@JvmSynthetic
suspend fun Script.buyFromShop(itemId: Int, amount: ShopAmount): Boolean {
    if (!showShopTab(sell = false)) return false
    val listed = Shop.stock.firstOrNull { it.id == itemId && it.amount > 0 } ?: return false
    val before = inventory.count(itemId)
    if (!listed.slot.click(amount.buyOption)) return false
    waitThenDelayUntil(gaussian(150L, 900L), gaussian(2400L, 250_000L)) { inventory.count(itemId) > before }
    return inventory.count(itemId) > before
}

/** Buys [amount] of the item named [name] from the open shop's stock; true once the backpack holds more of it. */
@JvmSynthetic
suspend fun Script.buyFromShop(name: String, amount: ShopAmount): Boolean {
    val id = Shop.stock.firstOrNull { it.name == name && it.amount > 0 }?.id ?: return false
    return buyFromShop(id, amount)
}

/** Sells [amount] of [itemId] from the backpack to the open shop; true once the backpack holds fewer. */
@JvmSynthetic
suspend fun Script.sellToShop(itemId: Int, amount: ShopAmount): Boolean {
    if (!showShopTab(sell = true)) return false
    val carried = inventory.firstOrNull { it.id == itemId } ?: return false
    val before = inventory.count(itemId)
    if (!shopRow(carried.slot.slotId).click(amount.sellOption)) return false
    waitThenDelayUntil(gaussian(150L, 900L), gaussian(2400L, 250_000L)) { inventory.count(itemId) < before }
    return inventory.count(itemId) < before
}

/** Sells [amount] of the item named [name] from the backpack to the open shop; true once the backpack holds fewer. */
@JvmSynthetic
suspend fun Script.sellToShop(name: String, amount: ShopAmount): Boolean {
    val id = inventory.firstOrNull { it.name == name }?.id ?: return false
    return sellToShop(id, amount)
}

private suspend fun Script.showShopTab(sell: Boolean): Boolean {
    if (!Shop.isOpen) return false
    val showing = { if (sell) Shop.isSellTabShowing else Shop.isBuyTabShowing }
    if (showing()) return true
    if (!(if (sell) Shop.showSellTab() else Shop.showBuyTab())) return false
    waitThenDelayUntil(gaussian(150L, 900L), gaussian(2000L, 160_000L)) { showing() }
    return showing()
}
