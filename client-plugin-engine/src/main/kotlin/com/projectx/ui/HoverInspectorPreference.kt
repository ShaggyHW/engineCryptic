package com.projectx.ui

import java.io.File

/** Whether holding CTRL shows the hover details card. Off unless turned on. */
internal object HoverInspectorPreference {
    private val on = File(System.getProperty("user.home"), ".projectx/hover-inspector-on")

    val enabled: Setting<Boolean> = setting(on.exists())

    fun save(enabled: Boolean) {
        if (enabled) on.apply { parentFile.mkdirs() }.createNewFile() else on.delete()
    }
}
