package com.projectx.script.api

import world.gregs.voidps.gameval.Gameval
import kotlin.test.Test
import kotlin.test.assertNotNull

class RunePouchTest {

    @Test
    fun `every name the pouch reader resolves is in the gamevals`() {
        assertNotNull(Gameval.id(Gameval.PARAM, "pvpwild_runepouch_size"))
        assertNotNull(Gameval.id(Gameval.ENUM, "pvpwild_int_to_rune"))
        assertNotNull(Gameval.id(Gameval.INV, "necromancy_nexus"))
        for (slot in 1..4) {
            assertNotNull(Gameval.id(Gameval.VARBIT_OBJECT, "pvpwild_runetype$slot"), "pvpwild_runetype$slot")
            assertNotNull(Gameval.id(Gameval.VARBIT_OBJECT, "pvpwild_rune_amount$slot"), "pvpwild_rune_amount$slot")
        }
    }
}
