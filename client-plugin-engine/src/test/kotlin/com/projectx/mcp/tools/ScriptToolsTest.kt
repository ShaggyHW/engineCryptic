package com.projectx.mcp.tools

import com.projectx.mcp.tools.ScriptTools.StartVerdict
import com.projectx.store.StartRefusal.Reason
import kotlin.test.Test
import kotlin.test.assertEquals

class ScriptToolsTest {
    @Test
    fun `a start still being checked is waited on, not reported as refused`() {
        assertEquals(StartVerdict.KEEP_WAITING, ScriptTools.verdict(Reason.CHECKING))
        assertEquals(StartVerdict.KEEP_WAITING, ScriptTools.verdict(Reason.INSTANCE_CHECKING))
    }

    @Test
    fun `a store that now says yes gets the script started again`() {
        assertEquals(StartVerdict.START_AGAIN, ScriptTools.verdict(Reason.CONFIRMED))
        assertEquals(StartVerdict.START_AGAIN, ScriptTools.verdict(Reason.INSTANCE_READY))
    }

    @Test
    fun `every other answer is a real refusal`() {
        val refusals = Reason.entries - setOf(Reason.CHECKING, Reason.INSTANCE_CHECKING, Reason.CONFIRMED, Reason.INSTANCE_READY)
        for (reason in refusals) assertEquals(StartVerdict.REFUSED, ScriptTools.verdict(reason), reason.name)
    }
}
