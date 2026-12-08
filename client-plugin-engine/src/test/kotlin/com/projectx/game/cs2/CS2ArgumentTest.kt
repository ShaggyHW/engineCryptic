package com.projectx.game.cs2

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CS2ArgumentTest {
    @Test
    fun `a string fits while it is 23 windows-1252 characters or fewer`() {
        assertNull(CS2Executor.stringArgProblem(""))
        assertNull(CS2Executor.stringArgProblem("a".repeat(CS2Executor.MAX_STRING_CHARS)))
        assertNull(CS2Executor.stringArgProblem("Café – 50€"))
    }

    @Test
    fun `a string too long or outside windows-1252 is refused`() {
        assertEquals("24 characters; the limit is 23", CS2Executor.stringArgProblem("a".repeat(24)))
        assertNotNull(CS2Executor.stringArgProblem("日本"))
    }

    @Test
    fun `a call is refused before it is queued rather than run on a clipped list`() {
        val pending = CS2Executor.pendingCount()
        assertFailsWith<IllegalArgumentException> { CS2Executor.executeScript(1, 1, 2, 3, 4, 5, 6, 7) }
        assertFailsWith<IllegalArgumentException> { CS2Executor.executeScript(1, "a".repeat(24)) }
        assertFailsWith<IllegalArgumentException> { CS2Executor.queueForResult(1, listOf("日本")) }
        assertEquals(pending, CS2Executor.pendingCount())
    }
}
