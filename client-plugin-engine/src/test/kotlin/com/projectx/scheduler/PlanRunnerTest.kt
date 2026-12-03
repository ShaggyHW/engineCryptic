package com.projectx.scheduler

import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlanRunnerTest {
    private companion object {
        val START: Long = Instant.parse("2026-12-03T10:00:00Z").toEpochMilli()
    }

    private class FakeHost(var loggedIn: Boolean = true, private val known: Set<String> = setOf("Fishing", "Mining", "Agility", "Farming")) : PlanHost {
        var time = START
        var rolled = 0.0
        var inLobby = false
        val running = mutableSetOf<String>()
        val started = mutableListOf<String>()
        val settingsGiven = mutableListOf<Map<String, JsonPrimitive>>()
        val stopped = mutableListOf<String>()
        val unsafe = mutableSetOf<String>()
        val tasks = mutableListOf<TaskKind>()
        val failingPresets = mutableSetOf<Int>()
        val usage = HashMap<String, Long>()
        val notices = mutableListOf<String>()
        private var outcome: TaskOutcome? = null

        override fun loggedIn() = loggedIn
        override fun inLobby() = inLobby
        override fun start(script: String, settings: Map<String, JsonPrimitive>): String? {
            if (script !in known) return null
            running += script
            started += script
            settingsGiven += settings
            return script
        }
        override fun isRunning(name: String) = name in running
        override fun safeToStop(name: String) = name !in unsafe
        override fun stop(name: String) {
            stopped += name
            running -= name
        }
        override fun startTask(task: TaskKind) {
            tasks += task
            outcome = when (task) {
                is TaskKind.Preset -> TaskOutcome(if (task.number in failingPresets) "no bank could be reached" else null)
                TaskKind.LogOut -> TaskOutcome(null).also { loggedIn = false; inLobby = true }
                TaskKind.LogIn -> TaskOutcome(null).also { loggedIn = true; inLobby = false }
            }
        }
        override fun taskOutcome() = outcome
        override fun cancelTask() { outcome = null }
        override fun usedToday(script: String) = usage[script] ?: 0L
        override fun addUsage(script: String, millis: Long) { usage.merge(script, millis, Long::plus) }
        override fun notify(title: String, message: String) { notices += "$title: $message" }
        override fun now() = time
        override fun zone(): ZoneId = ZoneOffset.UTC
        override fun random() = rolled

        fun advance(minutes: Double, runner: PlanRunner) {
            val end = time + (minutes * 60_000).toLong()
            while (time < end) {
                time += 1_000
                runner.tick()
            }
        }
    }

    private fun plan(repeat: Boolean = false, vararg steps: PlanStep) =
        ScriptPlan("Test", steps.toList(), repeat, pauseMinSeconds = 10, pauseMaxSeconds = 10)

    @Test
    fun `each script runs for its while, then the next one starts after a pause`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 30, 30), PlanStep("Mining", 20, 20)), host)
        runner.tick()
        assertEquals(listOf("Fishing"), host.started)
        host.advance(29.9, runner)
        assertTrue(host.isRunning("Fishing"))
        host.advance(0.2, runner)
        assertEquals(listOf("Fishing"), host.stopped)
        host.advance(0.5, runner)
        assertEquals(listOf("Fishing", "Mining"), host.started)
        host.advance(21.0, runner)
        assertTrue(runner.finished)
        assertEquals("Finished", runner.describe())
    }

    @Test
    fun `a run length is drawn between the shortest and longest`() {
        val host = FakeHost().apply { rolled = 0.999 }
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 10, 20)), host)
        runner.tick()
        host.advance(19.9, runner)
        assertTrue(host.isRunning("Fishing"), "a roll near 1 runs close to the longest")
        host.advance(0.2, runner)
        assertFalse(host.isRunning("Fishing"))
    }

    @Test
    fun `a repeating plan starts over after its last script`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(true, PlanStep("Fishing", 1, 1), PlanStep("Mining", 1, 1)), host)
        runner.tick()
        host.advance(3.0, runner)
        assertEquals(listOf("Fishing", "Mining", "Fishing"), host.started)
        assertFalse(runner.finished)
    }

    @Test
    fun `a script that stops by itself moves the plan on early`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 60, 60), PlanStep("Mining", 5, 5)), host)
        runner.tick()
        host.advance(1.0, runner)
        host.running -= "Fishing"
        host.advance(0.5, runner)
        assertEquals(listOf("Fishing", "Mining"), host.started)
        assertEquals(emptyList(), host.stopped, "a script that ended is not stopped again")
    }

    @Test
    fun `nothing starts until the player is in game, and time logged out does not count`() {
        val host = FakeHost(loggedIn = false)
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 10, 10)), host)
        host.advance(5.0, runner)
        assertEquals(emptyList(), host.started)
        assertTrue(runner.describe().startsWith("Waiting to be in game"))
        host.loggedIn = true
        runner.tick()
        host.advance(5.0, runner)
        host.loggedIn = false
        host.advance(30.0, runner)
        host.loggedIn = true
        host.advance(4.9, runner)
        assertTrue(host.isRunning("Fishing"), "the half hour logged out is added back")
        host.advance(0.2, runner)
        assertFalse(host.isRunning("Fishing"))
    }

    @Test
    fun `a script that will not start is reported and skipped`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Not a script", 5, 5), PlanStep("Agility", 5, 5)), host)
        runner.tick()
        assertNotNull(runner.problem)
        host.advance(0.5, runner)
        assertEquals(listOf("Agility"), host.started)
    }

    @Test
    fun `cancelling stops the running script and ends the plan`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 5, 5)), host)
        runner.tick()
        runner.cancel()
        assertEquals(listOf("Fishing"), host.stopped)
        assertTrue(runner.finished)
        assertNull(runner.current)
    }

    @Test
    fun `a plan is read from the launcher's json and checked`() {
        val ok = ScriptPlan.parse("""{"name":"Skills","repeat":true,"steps":[{"script":" Fishing ","min_minutes":30,"max_minutes":60}]}""").getOrThrow()
        assertEquals("Fishing", ok.steps.single().script)
        assertEquals(30, ok.steps.single().minMinutes)
        assertTrue(ok.repeat)
        assertEquals(ScriptPlan.DEFAULT_PAUSE_MIN_SECONDS, ok.pauseMinSeconds)
        assertTrue(ScriptPlan.parse("""{"name":"x","steps":[]}""").isFailure)
        assertTrue(ScriptPlan.parse("""{"name":"x","steps":[{"script":"Fishing","min_minutes":60,"max_minutes":30}]}""").isFailure)
        assertTrue(ScriptPlan.parse("not json").isFailure)
    }

    @Test
    fun `a step's own settings go to its script`() {
        val plan = ScriptPlan.parse(
            """{"name":"x","steps":[{"script":"Fishing","min_minutes":5,"max_minutes":5,"settings":{"bank":true,"spot":"Barbarian","count":3,"nested":{"a":1}}}]}""",
        ).getOrThrow()
        val host = FakeHost()
        PlanRunner(plan, host).tick()
        assertEquals(
            mapOf("bank" to JsonPrimitive(true), "spot" to JsonPrimitive("Barbarian"), "count" to JsonPrimitive(3L)),
            host.settingsGiven.single(),
        )
    }

    private fun timedPlan(vararg timed: TimedTask, steps: List<PlanStep> = listOf(PlanStep("Fishing", 600, 600))) =
        ScriptPlan("Test", steps, repeat = true, pauseMinSeconds = 10, pauseMaxSeconds = 10, timed = timed.toList())

    @Test
    fun `a step's bank preset is loaded before its script starts`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 5, 5, preset = 4)), host)
        runner.tick()
        assertEquals(listOf<TaskKind>(TaskKind.Preset(4)), host.tasks)
        runner.tick()
        assertEquals(listOf("Fishing"), host.started)
    }

    @Test
    fun `a preset that cannot be loaded skips its script and says why`() {
        val host = FakeHost().apply { failingPresets += 4 }
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 5, 5, preset = 4), PlanStep("Mining", 5, 5)), host)
        host.advance(0.5, runner)
        assertEquals(listOf("Mining"), host.started)
        assertTrue(runner.problem!!.contains("no bank could be reached"))
        assertEquals(1, host.notices.size, "the player is told")
    }

    @Test
    fun `a timed script pauses the rotation, then the paused script carries on for the rest of its time`() {
        val host = FakeHost()
        val plan = timedPlan(TimedTask(PlanStep("Farming", 10, 10, preset = 2), 300, 300), steps = listOf(PlanStep("Fishing", 400, 400)))
        val runner = PlanRunner(plan, host)
        runner.tick()
        assertEquals(listOf("Fishing"), host.started)
        host.advance(300.0, runner)
        assertEquals(listOf("Fishing"), host.stopped, "Fishing makes way when Farming comes due")
        host.advance(0.5, runner)
        assertEquals(listOf("Fishing", "Farming"), host.started)
        assertTrue(TaskKind.Preset(2) in host.tasks)
        host.advance(10.5, runner)
        assertEquals(listOf("Fishing", "Farming", "Fishing"), host.started)
        host.advance(99.0, runner)
        assertTrue(host.isRunning("Fishing"), "Fishing still had 100 of its 400 minutes left")
        host.advance(2.0, runner)
        assertEquals(listOf("Fishing", "Farming", "Fishing"), host.stopped, "and stops when they are up")
    }

    @Test
    fun `a timed script runs again on its interval, and first at the start when asked`() {
        val host = FakeHost()
        val runner = PlanRunner(timedPlan(TimedTask(PlanStep("Farming", 5, 5), 60, 60, runFirst = true)), host)
        runner.tick()
        assertEquals(listOf("Farming"), host.started)
        host.advance(5.5, runner)
        assertEquals(listOf("Farming", "Fishing"), host.started)
        host.advance(55.0, runner)
        assertEquals("Farming", host.started.last(), "an hour after it last started")
    }

    @Test
    fun `a script that says it is not safe to stop is waited on before a timed script takes over`() {
        val host = FakeHost()
        val runner = PlanRunner(timedPlan(TimedTask(PlanStep("Farming", 5, 5), 30, 30)), host)
        runner.tick()
        host.unsafe += "Fishing"
        host.advance(33.0, runner)
        assertEquals(emptyList(), host.stopped)
        assertTrue(runner.describe().contains("waiting for a safe moment"))
        host.unsafe.clear()
        host.advance(0.1, runner)
        assertEquals(listOf("Fishing"), host.stopped)
    }

    @Test
    fun `a stop that never becomes safe is forced after ten minutes`() {
        val host = FakeHost()
        val runner = PlanRunner(timedPlan(TimedTask(PlanStep("Farming", 5, 5), 30, 30)), host)
        runner.tick()
        host.unsafe += "Fishing"
        host.advance(39.0, runner)
        assertEquals(emptyList(), host.stopped)
        host.advance(1.5, runner)
        assertEquals(listOf("Fishing"), host.stopped)
    }

    @Test
    fun `a break logs out after its play time, then logs back in and carries on`() {
        val host = FakeHost()
        val plan = ScriptPlan(
            "Test", listOf(PlanStep("Fishing", 600, 600)), repeat = true, pauseMinSeconds = 10, pauseMaxSeconds = 10,
            breaks = Breaks(120, 120, 15, 15),
        )
        val runner = PlanRunner(plan, host)
        runner.tick()
        host.advance(120.5, runner)
        assertEquals(listOf("Fishing"), host.stopped)
        host.advance(0.5, runner)
        assertTrue(TaskKind.LogOut in host.tasks)
        assertFalse(host.loggedIn)
        assertTrue(runner.describe().startsWith("On a break until"))
        host.advance(14.0, runner)
        assertFalse(host.loggedIn)
        host.advance(1.5, runner)
        assertTrue(host.loggedIn)
        assertEquals(listOf("Fishing", "Fishing"), host.started, "the paused script resumes after the break")
    }

    @Test
    fun `outside its play hours the account logs out until they start`() {
        val host = FakeHost()
        val plan = ScriptPlan(
            "Test", listOf(PlanStep("Fishing", 600, 600)), repeat = true, pauseMinSeconds = 10, pauseMaxSeconds = 10,
            playHours = PlayHours(12 * 60, 14 * 60),
        )
        val runner = PlanRunner(plan, host)
        runner.tick()
        runner.tick()
        assertEquals(emptyList(), host.started)
        assertFalse(host.loggedIn)
        assertTrue(runner.describe().startsWith("Outside play hours until 12:00"), runner.describe())
        host.advance(121.0, runner)
        assertTrue(host.loggedIn)
        assertEquals(listOf("Fishing"), host.started)
        host.advance(120.0, runner)
        assertEquals(listOf("Fishing"), host.stopped, "14:00 ends the session")
        assertFalse(host.loggedIn)
    }

    @Test
    fun `play hours can run past midnight`() {
        val night = PlayHours(22 * 60, 2 * 60)
        assertTrue(night.contains(23 * 60))
        assertTrue(night.contains(60))
        assertFalse(night.contains(12 * 60))
    }

    @Test
    fun `a daily limit shortens the run and leaves the script out once used up`() {
        val host = FakeHost().apply { usage["Fishing"] = 50 * 60_000L }
        val runner = PlanRunner(plan(true, PlanStep("Fishing", 30, 30, dailyLimitMinutes = 60), PlanStep("Mining", 30, 30)), host)
        runner.tick()
        host.advance(9.9, runner)
        assertTrue(host.isRunning("Fishing"))
        host.advance(0.2, runner)
        assertFalse(host.isRunning("Fishing"), "only 10 of today's 60 minutes were left")
        host.advance(31.0, runner)
        assertEquals(listOf("Fishing", "Mining", "Mining"), host.started, "Fishing sits out the rest of the day")
    }

    @Test
    fun `when every script has used its day the account logs out until tomorrow`() {
        val host = FakeHost().apply { usage["Fishing"] = 60 * 60_000L }
        val runner = PlanRunner(plan(true, PlanStep("Fishing", 30, 30, dailyLimitMinutes = 60)), host)
        runner.tick()
        runner.tick()
        assertFalse(host.loggedIn)
        assertTrue(runner.describe().startsWith("Daily limits reached until 00:"), runner.describe())
    }

    @Test
    fun `a script that keeps failing is left out for the day`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(true, PlanStep("Fishing", 30, 30), PlanStep("Mining", 1, 1)), host)
        runner.tick()
        repeat(3) {
            host.running -= "Fishing"
            host.advance(0.5, runner)
            host.advance(1.5, runner)
        }
        assertEquals(3, host.notices.size)
        assertTrue(runner.problem!!.contains("Left out for the rest of today"))
        val fishingStarts = host.started.count { it == "Fishing" }
        host.advance(10.0, runner)
        assertEquals(fishingStarts, host.started.count { it == "Fishing" })
    }

    @Test
    fun `with stop chosen, repeated failures end the plan and log out`() {
        val host = FakeHost()
        val plan = ScriptPlan(
            "Test", listOf(PlanStep("Not a script", 5, 5)), repeat = true, pauseMinSeconds = 10, pauseMaxSeconds = 10,
            onFailure = FailurePolicy(notify = false, limit = 2, stop = true),
        )
        val runner = PlanRunner(plan, host)
        host.advance(1.0, runner)
        assertTrue(runner.finished)
        assertFalse(host.loggedIn)
        assertTrue(host.notices.isEmpty())
        assertTrue(runner.problem!!.contains("Plan stopped after 2 failures"))
    }

    @Test
    fun `a client dropped to the lobby mid-plan logs back in`() {
        val host = FakeHost()
        val runner = PlanRunner(plan(false, PlanStep("Fishing", 60, 60)), host)
        runner.tick()
        host.loggedIn = false
        host.inLobby = true
        host.advance(0.4, runner)
        assertTrue(TaskKind.LogIn !in host.tasks, "a moment's grace first")
        host.advance(0.2, runner)
        assertTrue(host.loggedIn)
    }

    @Test
    fun `timed scripts, breaks, hours and failure handling are read from the launcher's json`() {
        val plan = ScriptPlan.parse(
            """{"name":"x","steps":[{"script":"Fishing","min_minutes":30,"max_minutes":60,"preset":3,"daily_limit_minutes":120}],
               "timed":[{"script":"Farming","min_minutes":10,"max_minutes":15,"every_min_minutes":240,"every_max_minutes":260,"run_first":true}],
               "breaks":{"every_min_minutes":120,"every_max_minutes":180,"min_minutes":10,"max_minutes":30},
               "play_hours":{"start":"09:00","end":"23:30"},
               "on_failure":{"notify":false,"limit":5,"stop":true}}""",
        ).getOrThrow()
        assertEquals(3, plan.steps.single().preset)
        assertEquals(120, plan.steps.single().dailyLimitMinutes)
        assertEquals(TimedTask(PlanStep("Farming", 10, 15), 240, 260, runFirst = true), plan.timed.single())
        assertEquals(Breaks(120, 180, 10, 30), plan.breaks)
        assertEquals(PlayHours(9 * 60, 23 * 60 + 30), plan.playHours)
        assertEquals(FailurePolicy(notify = false, limit = 5, stop = true), plan.onFailure)
        assertTrue(ScriptPlan.parse("""{"name":"x","steps":[{"script":"F","min_minutes":5,"preset":19}]}""").isFailure)
        assertTrue(ScriptPlan.parse("""{"name":"x","steps":[{"script":"F","min_minutes":5}],"play_hours":{"start":"25:00","end":"10:00"}}""").isFailure)
        assertTrue(
            ScriptPlan.parse("""{"name":"x","timed":[{"script":"Farming","min_minutes":5,"every_min_minutes":60}]}""").isSuccess,
            "a plan of timed scripts alone is fine",
        )
    }

    @Test
    fun `script time used today survives a restart and starts again tomorrow`() {
        val file = File(Files.createTempDirectory("plans").toFile(), "usage.json")
        val today = LocalDate.of(2026, 12, 3)
        PlanUsage(file).apply {
            add("Pixie", "Fishing", 90_000, today)
            flush()
        }
        assertEquals(90_000, PlanUsage(file).used("Pixie", "fishing", today))
        assertEquals(0, PlanUsage(file).used("Other", "Fishing", today))
        assertEquals(0, PlanUsage(file).used("Pixie", "Fishing", today.plusDays(1)))
        file.parentFile.deleteRecursively()
    }
}
