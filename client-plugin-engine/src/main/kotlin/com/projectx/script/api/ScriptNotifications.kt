package com.projectx.script.api

import com.projectx.script.Script
import com.projectx.script.ScriptDescription
import com.projectx.util.Configuration
import com.projectx.util.showNotification
import java.awt.SystemTray
import java.util.ArrayDeque
import java.util.Collections
import java.util.WeakHashMap

/**
 * Tells the player something worth leaving the game for: a rare drop, a stop, a death. It goes wherever they asked for
 * notifications in the overlay's Settings (their Discord webhook, the system tray, a sound), titled with the
 * script's name. Returns false when the player turned every channel off, or when it was held back: the same message
 * again within five minutes, or more than six from one script in a minute. Never call it on every loop.
 */
fun Script.sendNotification(message: String): Boolean = sendNotification(scriptName(), message)

/** [sendNotification] under a [title] of the script's choosing. */
fun Script.sendNotification(title: String, message: String): Boolean {
    if (!notificationsEnabled() || !NotificationThrottle.shared.allow(this, message)) return false
    showNotification(title, message)
    return true
}

private fun notificationsEnabled(): Boolean {
    val settings = Configuration.config
    val discord = settings.discordEnabled && settings.discordWebhookUrl.isNotBlank()
    return discord || (settings.systemTrayEnabled && SystemTray.isSupported())
}

private fun Script.scriptName() = javaClass.getAnnotation(ScriptDescription::class.java)?.name ?: javaClass.simpleName

internal class NotificationThrottle(
    private val clock: () -> Long = System::currentTimeMillis,
    private val perMinute: Int = 6,
    private val repeatAfterMillis: Long = 300_000,
) {
    private class History(val sent: ArrayDeque<Long> = ArrayDeque(), var lastMessage: String? = null, var lastAt: Long = 0)

    private val histories: MutableMap<Any, History> = Collections.synchronizedMap(WeakHashMap())

    fun allow(sender: Any, message: String): Boolean {
        val now = clock()
        val history = synchronized(histories) { histories.getOrPut(sender) { History() } }
        synchronized(history) {
            if (message == history.lastMessage && now - history.lastAt < repeatAfterMillis) return false
            while (history.sent.isNotEmpty() && now - history.sent.first() >= 60_000) history.sent.removeFirst()
            if (history.sent.size >= perMinute) return false
            history.sent.addLast(now)
            history.lastMessage = message
            history.lastAt = now
            return true
        }
    }

    companion object {
        val shared = NotificationThrottle()
    }
}
