package com.projectx.ui.hover

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.hooks.Priority
import com.projectx.game.input.Key
import com.projectx.game.input.action.ActionInput
import com.projectx.game.math.Vector2f
import com.projectx.game.math.Vector3f
import com.projectx.game.math.WorldToScreen
import com.projectx.game.nxt.MainState
import com.projectx.game.nxt.interfaces.InterfaceComponent
import com.projectx.game.nxt.interfaces.InterfaceInspector
import com.projectx.game.nxt.interfaces.ScreenRect
import com.projectx.game.nxt.interfaces.readableText
import com.projectx.scene.SceneSnapshot
import com.projectx.scene.SceneSnapshot.FineCoord
import com.projectx.script.api.RunePouch
import com.projectx.script.api.inventory
import com.projectx.ui.HoverInspectorPreference
import com.projectx.ui.backend.dsl.ImGuiDsl.backgroundDrawList
import com.projectx.ui.backend.dsl.scopes.BackgroundDrawListScope
import com.projectx.ui.backend.native.NativeBridge
import com.projectx.ui.backend.rendering.ImGUIRender
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.gameval.Gameval

/**
 * While CTRL is held, a card by the cursor names what is under it: an interface component, the item in it, or an NPC,
 * ground item or object in the world. CTRL+C copies the card. Built on the game thread with the rest of the UI frame.
 */
object HoverInspector {
    private const val PAD = 6f
    private const val LINE_GAP = 2f
    private const val CURSOR_OFFSET = 18f
    private const val SCENE_RANGE = 30
    private const val HALF_TILE = 256f
    private const val COPIED_SHOWN_MS = 1500L

    private val PLATE = 0xF0101014.toInt()
    private val BORDER = 0xFF3A3A44.toInt()
    private val TITLE = 0xFF00E5FF.toInt()
    private val RULE = 0xFF8A8A99.toInt()
    private val TEXT = 0xFFE8E8EE.toInt()
    private val HINT = 0xFF8A8A99.toInt()
    private val COPIED = 0xFF7CFC9A.toInt()

    private sealed interface Line {
        val text: String
    }

    private data class Title(override val text: String) : Line
    private data class Rule(override val text: String) : Line
    private data class Field(val key: String, val value: Any?) : Line {
        override val text: String get() = "$key: ${value ?: "-"}"
    }

    private var copyHeld = false
    private var copiedAt = 0L

    @JvmStatic
    @ImGUIRender(priority = Priority.LOW)
    fun render() {
        if (!HoverInspectorPreference.enabled.value) return
        if (Bootstrap.client.mainState != MainState.LOGGED_IN) return
        if (!ActionInput.isKeyDown(Key.LCTRL.native)) {
            copyHeld = false
            return
        }
        val (x, y) = NativeBridge.getMousePos()
        val lines = interfaceCard(x, y) ?: worldCard(x, y) ?: return

        val copying = ActionInput.isKeyDown(Key.C.native)
        if (copying && !copyHeld && NativeBridge.clipboardSupported) {
            NativeBridge.setClipboardText(lines.joinToString("\n") { it.text })
            copiedAt = System.currentTimeMillis()
        }
        copyHeld = copying
        val footer = if (System.currentTimeMillis() - copiedAt < COPIED_SHOWN_MS) "Copied" else "CTRL+C to copy"
        backgroundDrawList { card(x, y, lines, footer) }
    }

    private fun interfaceCard(x: Float, y: Float): List<Line>? {
        val hit = componentAt(x, y) ?: return null
        val (owner, child) = hit
        val shown = child ?: owner
        val subComponent = child?.slotId ?: -1
        val componentBlock = listOf(
            Rule("---Component---"),
            Field("Interface", owner.interfaceId),
            Field("Component", owner.componentId),
            Field("SubComponent", subComponent),
            Field("Name", Gameval.componentLabel(owner.interfaceId, owner.componentId).substringBefore(" (")),
        )
        val itemId = shown.itemId
        val obj = Cache.obj(itemId)?.takeIf { itemId >= 0 && it.name != "null" }
        if (obj == null) {
            return listOf(
                Title("Component Info"),
                Field("Target", if (child == null) readableText(shown.text) else null),
                Field("Action", firstOp(shown.ops) ?: firstOp(owner.ops)),
            ) + componentBlock
        }
        val lines = mutableListOf<Line>(
            Title("Item Info"),
            Field("ID", itemId),
            Field("Name", obj.name),
        )
        if (shown.stackSize > 1) lines += Field("Amount", shown.stackSize)
        lines += Field("Members", obj.members)
        lines += Field("Tradeable", obj.exchangeable)
        lines += Field("Category", obj.category.takeIf { it >= 0 }?.let { Gameval.label(Gameval.CATEGORY, it) })
        lines += Field("Action", firstOp(obj.inventoryActions.toList()) ?: firstOp(shown.ops))
        lines += Field("Container", "${componentLabel(owner)}${if (subComponent >= 0) " [slot $subComponent]" else ""}")
        lines += pouchLines(owner, subComponent)
        return lines + componentBlock
    }

    private fun componentLabel(owner: InterfaceComponent): String {
        val full = Gameval.componentLabel(owner.interfaceId, owner.componentId)
        return full.substringBefore(" (").substringAfter(':')
    }

    /** A rune pouch in the backpack lists its runes; the item's own vars live on the inventory, not the component. */
    private fun pouchLines(owner: InterfaceComponent, slot: Int): List<Line> {
        val backpack = inventory
        if (slot < 0 || owner.interfaceId != backpack.interfaceId || owner.componentId != backpack.componentId) return emptyList()
        val item = backpack[slot] ?: return emptyList()
        if (!RunePouch.isPouch(item)) return emptyList()
        val runes = RunePouch.contents(item)
        return listOf(Rule("---Runes---")) +
            if (runes.isEmpty()) listOf(Field("Empty", "${RunePouch.size(item)} slots")) else runes.map { Field(it.name, it.amount) }
    }

    /**
     * The smallest drawn component under the cursor. A layer only counts through the slot child under the cursor, so
     * the full-screen layers the world is seen through never claim it.
     */
    private fun componentAt(x: Float, y: Float): Pair<InterfaceComponent, InterfaceComponent?>? {
        var best: Pair<InterfaceComponent, InterfaceComponent?>? = null
        var bestArea = Long.MAX_VALUE
        for (interfaceId in InterfaceInspector.loadedInterfaces()) {
            for (candidate in InterfaceInspector.components(interfaceId)) {
                val rect = candidate.rect ?: continue
                if (!rect.contains(x, y)) continue
                val component = candidate.component
                if (component.isLayer) {
                    for (child in component.slotChildren) {
                        val childRect = child.screenRect?.takeIf { it.width > 0 && it.height > 0 } ?: continue
                        if (!childRect.contains(x, y) || childRect.area >= bestArea) continue
                        bestArea = childRect.area
                        best = component to child
                    }
                } else if (rect.area < bestArea) {
                    bestArea = rect.area
                    best = component to null
                }
            }
        }
        return best
    }

    private fun worldCard(x: Float, y: Float): List<Line>? {
        val scene = SceneSnapshot.collect(SCENE_RANGE)
        val point = Vector2f(x, y)

        scene.npcs.filter { npc -> covers(npc.fine, Cache.npc(npc.id)?.size ?: 1, Cache.npc(npc.id)?.size ?: 1, point) }
            .minByOrNull { distance(it.fine, point) }?.let { npc ->
                val type = Cache.npc(npc.id)
                return buildList {
                    add(Title("NPC Info"))
                    add(Field("ID", npc.id))
                    add(Field("Name", npc.name))
                    if (npc.typeId != npc.id) add(Field("Type ID", npc.typeId))
                    type?.combatLevel?.takeIf { it > 0 }?.let { add(Field("Combat", it)) }
                    add(Field("Action", firstOp(type?.options?.toList())))
                    if (npc.maxHealth > 0) add(Field("Health", "${npc.currentHealth}/${npc.maxHealth}"))
                    add(Field("Index", npc.serverIndex))
                    add(Field("Gameval", Gameval.name(Gameval.NPC, npc.id)))
                    add(Rule("---Tile---"))
                    add(Field("Tile", "${npc.tileX}, ${npc.tileY}, ${npc.plane}"))
                }
            }

        scene.items.filter { covers(it.fine, 1, 1, point) }.minByOrNull { distance(it.fine, point) }?.let { item ->
            val obj = Cache.obj(item.id)
            return buildList {
                add(Title("Ground Item Info"))
                add(Field("ID", item.id))
                add(Field("Name", item.name))
                if (item.amount > 1) add(Field("Amount", item.amount))
                add(Field("Members", obj?.members))
                add(Field("Tradeable", obj?.exchangeable))
                add(Field("Category", obj?.category?.takeIf { it >= 0 }?.let { Gameval.label(Gameval.CATEGORY, it) }))
                add(Rule("---Tile---"))
                add(Field("Tile", "${item.tileX}, ${item.tileY}, ${item.plane}"))
            }
        }

        scene.objects.filter { obj -> Cache.loc(obj.id).let { covers(obj.fine, it?.sizeX ?: 1, it?.sizeY ?: 1, point) } }
            .minByOrNull { distance(it.fine, point) }?.let { obj ->
                val type = Cache.loc(obj.id)
                return buildList {
                    add(Title("Object Info"))
                    add(Field("ID", obj.id))
                    add(Field("Name", obj.name))
                    if (obj.typeId != obj.id) add(Field("Type ID", obj.typeId))
                    add(Field("Action", firstOp(type?.options?.toList())))
                    add(Field("Shape", obj.shape))
                    add(Field("Gameval", Gameval.name(Gameval.LOC, obj.id)))
                    add(Rule("---Tile---"))
                    add(Field("Tile", "${obj.tileX}, ${obj.tileY}, ${obj.plane}"))
                }
            }
        return null
    }

    /** Whether [point] falls on the projected footprint, [sizeX] by [sizeY] tiles, centred on [fine]. */
    private fun covers(fine: FineCoord, sizeX: Int, sizeY: Int, point: Vector2f): Boolean {
        val dx = HALF_TILE * sizeX
        val dy = HALF_TILE * sizeY
        val corners = listOf(-dx to -dy, dx to -dy, dx to dy, -dx to dy).map { (ox, oy) ->
            WorldToScreen.worldToScreen(Vector3f(fine.x + ox, fine.y + oy, fine.z)) ?: return false
        }
        return insideConvex(corners, point)
    }

    private fun insideConvex(corners: List<Vector2f>, p: Vector2f): Boolean {
        var sign = 0
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            val side = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (side == 0) continue
            if (sign == 0) sign = side else if (side != sign) return false
        }
        return true
    }

    private fun distance(fine: FineCoord, point: Vector2f): Float {
        val centre = WorldToScreen.worldToScreen(Vector3f(fine.x, fine.y, fine.z)) ?: return Float.MAX_VALUE
        val dx = centre.x - point.x
        val dy = centre.y - point.y
        return dx * dx + dy * dy
    }

    private fun firstOp(ops: List<String?>?): String? = ops?.firstOrNull { !it.isNullOrBlank() }

    private fun ScreenRect.contains(px: Float, py: Float): Boolean = px >= x && py >= y && px <= x + width && py <= y + height

    private val ScreenRect.area: Long get() = width.toLong() * height.toLong()

    private fun BackgroundDrawListScope.card(mouseX: Float, mouseY: Float, lines: List<Line>, footer: String) {
        val (screenW, screenH) = NativeBridge.getDisplaySize()
        val sizes = lines.map { NativeBridge.calcTextSize(it.text) }
        val footerSize = NativeBridge.calcTextSize(footer)
        val width = (sizes.maxOf { it.first }.coerceAtLeast(footerSize.first)) + PAD * 2
        val lineHeight = sizes.maxOf { it.second } + LINE_GAP
        val height = lineHeight * (lines.size + 1) + PAD * 2

        val left = (mouseX + CURSOR_OFFSET).let { if (it + width > screenW) mouseX - CURSOR_OFFSET - width else it }.coerceAtLeast(0f)
        val top = (mouseY + CURSOR_OFFSET).let { if (it + height > screenH) screenH - height else it }.coerceAtLeast(0f)

        rectFilled(Vector2f(left, top), Vector2f(left + width, top + height), PLATE, rounding = 4f)
        rect(Vector2f(left, top), Vector2f(left + width, top + height), BORDER, rounding = 4f, thickness = 1f)
        lines.forEachIndexed { index, line ->
            val color = when (line) {
                is Title -> TITLE
                is Rule -> RULE
                is Field -> TEXT
            }
            text(Vector2f(left + PAD, top + PAD + index * lineHeight), color, line.text)
        }
        text(Vector2f(left + PAD, top + PAD + lines.size * lineHeight), if (footer == "Copied") COPIED else HINT, footer)
    }
}
