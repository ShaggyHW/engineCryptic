package com.projectx.scheduler

import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate

/**
 * How long each character has run each script today, kept on disk so a daily limit holds across plan changes, launcher
 * restarts and engine reloads. Only today is kept; a new day starts every count at zero.
 */
internal class PlanUsage(private val file: File) {
    private class Stored(val date: String? = null, val players: Map<String, Map<String, Long>>? = null)

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private var date: LocalDate? = null
    private val players = HashMap<String, HashMap<String, Long>>()
    private var dirty = false

    @Synchronized
    fun used(player: String, script: String, today: LocalDate): Long {
        load(today)
        return players[player]?.get(script.lowercase()) ?: 0L
    }

    @Synchronized
    fun add(player: String, script: String, millis: Long, today: LocalDate) {
        if (millis <= 0) return
        load(today)
        players.getOrPut(player) { HashMap() }.merge(script.lowercase(), millis, Long::plus)
        dirty = true
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        file.parentFile.mkdirs()
        val staged = Files.createTempFile(file.parentFile.toPath(), file.name, ".tmp")
        try {
            Files.writeString(staged, gson.toJson(Stored(date.toString(), players)))
            Files.move(staged, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            dirty = false
        } finally {
            Files.deleteIfExists(staged)
        }
    }

    private fun load(today: LocalDate) {
        if (date == today) return
        players.clear()
        date = today
        dirty = true
        if (!file.isFile) return
        val stored = try {
            gson.fromJson(file.readText(), Stored::class.java)
        } catch (e: JsonParseException) {
            println("[ScriptPlans] ${file.name} is unreadable, so today's script times start at zero: ${e.message}")
            null
        }
        if (stored?.date != today.toString()) return
        stored.players?.forEach { (player, scripts) -> players[player] = HashMap(scripts) }
        dirty = false
    }
}
