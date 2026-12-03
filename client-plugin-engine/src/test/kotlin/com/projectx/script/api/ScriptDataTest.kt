package com.projectx.script.api

import com.projectx.script.Script
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScriptDataTest {
    private class Fisher : Script() {
        override suspend fun loop() = Unit
    }

    private class Miner : Script() {
        override suspend fun loop() = Unit
    }

    data class Stats(val caught: Int = 0, val best: String = "none", val spots: List<String> = emptyList())

    private val originalRoot = ScriptDataStore.root
    private lateinit var root: File

    @BeforeTest
    fun useTemporaryRoot() {
        root = Files.createTempDirectory("script-data").toFile()
        ScriptDataStore.root = root
    }

    @AfterTest
    fun restoreRoot() {
        ScriptDataStore.root = originalRoot
        root.deleteRecursively()
    }

    @Test
    fun `saved data loads back as the same value`() {
        val script = Fisher()
        val stats = Stats(caught = 42, best = "Shark", spots = listOf("Catherby", "Fishing Guild"))
        script.saveData("stats", stats)
        assertEquals(stats, script.loadData<Stats>("stats"))
        assertEquals(stats, script.loadData("stats", Stats::class.java))
    }

    @Test
    fun `saving again replaces the old value and leaves no staged files`() {
        val script = Fisher()
        script.saveData("stats", Stats(caught = 1))
        script.saveData("stats", Stats(caught = 2))
        assertEquals(2, script.loadData<Stats>("stats")?.caught)
        assertEquals(listOf("stats.json"), script.dataDirectory.list()?.toList())
    }

    @Test
    fun `fields the file lacks keep the class defaults`() {
        val script = Fisher()
        File(script.dataDirectory, "stats.json").writeText("""{"caught": 7}""")
        assertEquals(Stats(caught = 7), script.loadData<Stats>("stats"))
    }

    @Test
    fun `nothing saved and broken files both load as null`() {
        val script = Fisher()
        assertNull(script.loadData<Stats>("stats"))
        File(script.dataDirectory, "stats.json").writeText("{ not json")
        assertNull(script.loadData<Stats>("stats"))
    }

    @Test
    fun `each script keeps its own data`() {
        Fisher().saveData("stats", Stats(caught = 5))
        assertNull(Miner().loadData<Stats>("stats"))
        assertTrue(Fisher().dataDirectory.name.endsWith("Fisher"))
    }

    @Test
    fun `delete removes the file once`() {
        val script = Fisher()
        script.saveData("stats", Stats())
        assertTrue(script.deleteData("stats"))
        assertFalse(script.deleteData("stats"))
        assertNull(script.loadData<Stats>("stats"))
    }

    @Test
    fun `names that could leave the folder are refused`() {
        val script = Fisher()
        for (name in listOf("../escape", "a/b", "a\b", ".hidden", "", "x".repeat(65))) {
            assertFailsWith<IllegalArgumentException>(name) { script.saveData(name, Stats()) }
        }
    }
}
