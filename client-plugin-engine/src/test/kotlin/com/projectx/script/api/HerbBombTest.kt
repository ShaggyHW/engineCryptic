package com.projectx.script.api

import world.gregs.voidps.gameval.Gameval
import kotlin.test.Test
import kotlin.test.assertEquals

class HerbBombTest {

    @Test
    fun `every bomb is an item the game names`() {
        val ids = HerbBomb.entries.associateWith { Gameval.id(Gameval.OBJ, it.gamevalName) }
        assertEquals(mapOf(HerbBomb.VULNERABILITY to 48951, HerbBomb.POISON to 48954, HerbBomb.STICKY to 48957), ids)
    }
}
