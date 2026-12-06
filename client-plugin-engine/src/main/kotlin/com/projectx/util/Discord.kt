package com.projectx.util

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.projectx.game.bootstrap.EngineThreads
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

object DiscordWebhook {

    private const val EMBED_COLOUR = 0x3498DB
    private const val QUEUE_LIMIT = 25
    private const val POST_GAP_MILLIS = 750L
    private const val MAX_RETRY_WAIT_MILLIS = 30_000L

    // One sender, spaced out, keeps every script together under Discord's per-webhook rate limit.
    private val sender = EngineThreads.owned(ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(QUEUE_LIMIT), { task ->
        Thread(task, "discord-webhook").apply { isDaemon = true }
    }, ThreadPoolExecutor.DiscardPolicy()))

    fun sendDiscordNotification(title: String, message: String) {
        val settings = Configuration.config
        if (!settings.discordEnabled || settings.discordWebhookUrl.isBlank()) return
        val body = payload(settings, title, message)
        sender.execute {
            post(settings.discordWebhookUrl, body)
            Thread.sleep(POST_GAP_MILLIS)
        }
    }

    private fun payload(settings: PersistentConfig, title: String, message: String): String {
        val embed = JsonObject().apply {
            addProperty("title", title)
            addProperty("description", message)
            addProperty("color", EMBED_COLOUR)
            addProperty("timestamp", Instant.now().toString())
            add("footer", JsonObject().apply { addProperty("text", "Project X Notification") })
        }
        return JsonObject().apply {
            addProperty("username", settings.discordUsername)
            if (settings.discordAvatarUrl.isNotBlank()) addProperty("avatar_url", settings.discordAvatarUrl)
            add("embeds", JsonArray().apply { add(embed) })
        }.toString()
    }

    private fun post(url: String, body: String, retried: Boolean = false) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Project X-Notifications/1.0")
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status == 429 && !retried) {
                val waitMillis = ((connection.getHeaderField("Retry-After")?.toDoubleOrNull() ?: 2.0) * 1000).toLong()
                connection.disconnect()
                connection = null
                Thread.sleep(waitMillis.coerceIn(0, MAX_RETRY_WAIT_MILLIS))
                post(url, body, retried = true)
            } else if (status !in 200..299) {
                val reason = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "Unknown error"
                println("Discord webhook failed with code $status: $reason")
            }
        } catch (e: Exception) {
            println("Failed to send Discord notification: ${e.message}")
        } finally {
            connection?.disconnect()
        }
    }
}
