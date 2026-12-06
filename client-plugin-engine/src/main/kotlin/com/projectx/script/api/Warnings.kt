package com.projectx.script.api

import com.projectx.game.interfaces.IFSlot
import com.projectx.script.Script
import com.projectx.util.gaussian
import world.gregs.voidps.gameval.Gameval

private val warningWindow by lazy { Gameval.requireId(Gameval.INTERFACE, "cws_warning_main") }
private val warningYes by lazy { Gameval.requireComponentHash("cws_warning_main:yes_text") }

/** True while the game's "are you sure?" warning is up, such as the one before climbing the Ranging Guild tower. */
fun isWarningOpen(): Boolean = interfaces.isOpen(warningWindow)

/**
 * Answers yes to the game's "are you sure?" warning and waits for it to close. Returns false when no warning is up
 * or it stays open. Java: `Wait.confirmWarning`.
 */
@JvmSynthetic
suspend fun Script.confirmWarning(): Boolean {
    if (!isWarningOpen()) return false
    if (!IFSlot(warningYes ushr 16, warningYes and 0xFFFF).click(1)) return false
    delayUntil(gaussian(2000L, 250_000L)) { !isWarningOpen() }
    return !isWarningOpen()
}
