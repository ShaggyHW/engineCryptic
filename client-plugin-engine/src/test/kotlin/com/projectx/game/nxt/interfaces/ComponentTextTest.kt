package com.projectx.game.nxt.interfaces

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ComponentTextTest {

    @Test
    fun `real component text is kept`() {
        assertEquals("0", readableText("0"))
        assertEquals("[Local]", readableText("[Local]"))
        assertEquals("<col=42fcaf>Forgotten</col> PixieLott<img=3>:", readableText("<col=42fcaf>Forgotten</col> PixieLott<img=3>:"))
        assertEquals("Price: £5 – café", readableText("Price: £5 – café"))
    }

    @Test
    fun `other kinds' data read as text is dropped`() {
        assertNull(readableText("��������"))
        assertNull(readableText(" U���"))
        assertNull(readableText("rF\u0004"))
        assertNull(readableText("�("))
        assertNull(readableText("\u000e~"))
        assertNull(readableText(""))
        assertNull(readableText("   "))
    }
}
