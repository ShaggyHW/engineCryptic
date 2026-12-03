package com.projectx.game.nxt.interfaces

/** The text field shares memory with other component kinds' data; anything not wholly printable is not text. */
internal fun readableText(raw: String): String? {
    if (raw.isBlank()) return null
    return raw.takeIf { text -> text.all { it.isPrintable() } }
}

private fun Char.isPrintable(): Boolean =
    this != '�' && !isISOControl() && !isSurrogate() && Character.getType(this) != Character.PRIVATE_USE.toInt() &&
        Character.getType(this) != Character.UNASSIGNED.toInt()
