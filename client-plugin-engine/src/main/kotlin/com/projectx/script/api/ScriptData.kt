package com.projectx.script.api

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.projectx.script.Script
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The folder a script keeps its own files in, `~/.projectx/script-data/<script class>/`, created on first use. It
 * survives restarts and engine updates, and no other script shares it.
 */
val Script.dataDirectory: File
    get() = ScriptDataStore.directoryFor(this).apply { mkdirs() }

/**
 * Saves [value] as JSON under [name] in the script's [dataDirectory], replacing what was there. The file is written
 * whole and then swapped in, so a crash mid-save never leaves half a file. [name] may use letters, digits, `.`, `_`
 * and `-`. Throws when the file cannot be written.
 */
fun Script.saveData(name: String, value: Any) = ScriptDataStore.save(ScriptDataStore.directoryFor(this), name, value)

/**
 * Reads what [saveData] stored under [name] back as a [type], or null when nothing was saved or the file is not valid
 * JSON for it. Fields the file lacks keep the class's own defaults, so give every property of a Kotlin class a
 * default value; one without defaults is built without running its constructor and missing fields come back null.
 */
fun <T : Any> Script.loadData(name: String, type: Class<T>): T? = ScriptDataStore.load(ScriptDataStore.directoryFor(this), name, type)

/** Kotlin form of [loadData]: `loadData<Stats>("stats") ?: Stats()`. */
inline fun <reified T : Any> Script.loadData(name: String): T? = loadData(name, T::class.java)

/** Removes what [saveData] stored under [name]. True when there was a file to remove. */
fun Script.deleteData(name: String): Boolean = ScriptDataStore.delete(ScriptDataStore.directoryFor(this), name)

internal object ScriptDataStore {

    var root = File(System.getProperty("user.home"), ".projectx/script-data")

    private val gson: Gson = GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues().create()
    private val validName = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}")

    fun directoryFor(script: Script) = File(root, script.javaClass.name)

    fun save(directory: File, name: String, value: Any) {
        val target = fileFor(directory, name).toPath()
        directory.mkdirs()
        val staged = Files.createTempFile(directory.toPath(), name, ".tmp")
        try {
            Files.writeString(staged, gson.toJson(value))
            Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staged)
        }
    }

    fun <T : Any> load(directory: File, name: String, type: Class<T>): T? {
        val file = fileFor(directory, name)
        if (!file.isFile) return null
        return try {
            gson.fromJson(file.readText(), type)
        } catch (e: JsonParseException) {
            println("[x] ${file.name} is not valid ${type.simpleName} data: ${e.message}")
            null
        }
    }

    fun delete(directory: File, name: String) = fileFor(directory, name).delete()

    private fun fileFor(directory: File, name: String): File {
        require(validName.matches(name)) { "Data name '$name' may only use letters, digits, '.', '_' and '-'" }
        return File(directory, "$name.json")
    }
}
