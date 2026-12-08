package com.projectx.script.api

import world.gregs.voidps.gameval.Gameval
import kotlin.test.Test
import kotlin.test.assertEquals

class InterfaceConstantsTest {

    private fun slot(name: String) = Gameval.requireComponentHash(name).let { (it ushr 16) to (it and 0xFFFF) }

    @Test
    fun `the make-x constants sit on the components the game names`() {
        assertEquals(slot("makex2012:make_click"), MakeX.PARENT to MakeX.MAKE_BUTTON)
        assertEquals(slot("makex2012:mainmodal_window_close_button"), MakeX.PARENT to MakeX.CLOSE_BUTTON)
        assertEquals(slot("makex2012_controls:items_list"), MakeX.PANEL to MakeX.GRID)
        assertEquals(slot("makex2012_controls:dropdown_click"), MakeX.PANEL to MakeX.CATEGORY_TOGGLE)
        assertEquals(slot("makex2012_controls:dropdown_build"), MakeX.PANEL to MakeX.CATEGORY_BUILD)
    }

    @Suppress("DEPRECATION")
    @Test
    fun `the smithing constants sit on the components the game names`() {
        assertEquals(slot("ms_smithing_makex:info_object_name"), Smithing.INTERFACE to Smithing.ITEM_NAME)
        assertEquals(slot("ms_smithing_makex:info_make_button_click"), Smithing.INTERFACE to Smithing.MAKE_BUTTON)
        assertEquals(slot("ms_smithing_makex:info_ingredients_layer"), Smithing.INTERFACE to Smithing.ITEM_LIST)
        assertEquals(slot("ms_smithing_makex:slider_build"), Smithing.INTERFACE to Smithing.QUANTITY_COUNTER)
        assertEquals(slot("ms_smithing_makex:slider_click"), Smithing.INTERFACE to Smithing.QUANTITY_SELECT)
    }
}
