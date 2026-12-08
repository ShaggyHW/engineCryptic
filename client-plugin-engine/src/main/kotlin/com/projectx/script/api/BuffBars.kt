package com.projectx.script.api

import com.projectx.game.nxt.OComponentKind
import com.projectx.game.nxt.interfaces.InterfaceComponent
import world.gregs.voidps.gameval.Gameval

/**
 * One icon on the buff or debuff bar, read straight off the bar, so it works for anything the bar draws, whether or
 * not an [effectNamed] struct describes it.
 */
class BarIcon(
    /** The icon itself; its [InterfaceComponent.graphicId] is the graphic the bar draws. */
    val icon: InterfaceComponent,
    private val labels: List<InterfaceComponent>,
) {
    val graphicId: Int
        get() = icon.graphicId

    /** The text the bar draws over the icon: its time left ("38m", "12") or stack count; "" when it shows none. */
    val text: String
        get() = labels.firstNotNullOfOrNull { label -> label.text.takeIf { it.isNotBlank() } }.orEmpty()
}

private val buffBar by lazy { Gameval.requireId(Gameval.INTERFACE, "buff_bar") }
private val debuffBar by lazy { Gameval.requireId(Gameval.INTERFACE, "debuff_bar") }
private val activityBuffBar by lazy { Gameval.requireId(Gameval.INTERFACE, "activity_buff_bar") }

/** Every icon on the buff bar right now. */
fun buffBarIcons(): List<BarIcon> = barIcons(buffBar)

/** Every icon on the debuff bar right now. */
fun debuffBarIcons(): List<BarIcon> = barIcons(debuffBar)

/** The buff bar icon drawn with graphic [graphicId], or null when the bar does not show it. */
fun buffBarIcon(graphicId: Int): BarIcon? = barIcons(buffBar).firstOrNull { it.graphicId == graphicId }

/** The debuff bar icon drawn with graphic [graphicId], or null when the bar does not show it. */
fun debuffBarIcon(graphicId: Int): BarIcon? = barIcons(debuffBar).firstOrNull { it.graphicId == graphicId }

/** Every icon on the activity buff bar, the row a boss fight shows under its health bar beside the phase. */
fun activityBuffBarIcons(): List<BarIcon> = barIcons(activityBuffBar)

/** The activity buff bar icon drawn with graphic [graphicId], or null when the bar does not show it. */
fun activityBuffBarIcon(graphicId: Int): BarIcon? = barIcons(activityBuffBar).firstOrNull { it.graphicId == graphicId }

/** Whether the buff bar shows an icon drawn with graphic [graphicId]. */
fun hasBuffIcon(graphicId: Int): Boolean = buffBarIcon(graphicId) != null

/** Whether the debuff bar shows an icon drawn with graphic [graphicId]. */
fun hasDebuffIcon(graphicId: Int): Boolean = debuffBarIcon(graphicId) != null

// Each bar slot is a layer the bar's script fills with a graphic for the icon and text for its timer and stacks; an
// empty slot has no children, and a slot the script hides is not drawn.
private fun barIcons(interfaceId: Int): List<BarIcon> {
    val bar = interfaces.getRaw(interfaceId) ?: return emptyList()
    return bar.mapNotNull { slot ->
        if (!slot.isLayer) return@mapNotNull null
        val children = slot.createdChildren
        val icon = children.firstOrNull { it.kind == OComponentKind.GRAPHIC && it.graphicId > 0 } ?: return@mapNotNull null
        if (!icon.onScreen) return@mapNotNull null
        BarIcon(icon, children.filter { it.kind == OComponentKind.TEXT })
    }
}
