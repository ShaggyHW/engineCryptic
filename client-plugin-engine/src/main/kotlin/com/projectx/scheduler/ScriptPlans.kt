package com.projectx.scheduler

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.bootstrap.EngineCommands
import com.projectx.game.nxt.MainState
import com.projectx.script.ConfigurableScript
import com.projectx.script.ScriptConfigStore
import com.projectx.script.Script
import com.projectx.script.ScriptExecutor
import com.projectx.script.api.StopGuards
import com.projectx.store.RunEnd
import com.projectx.store.RunReports
import com.projectx.util.showNotification
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ThreadLocalRandom

/**
 * The script plan this client is running, set by the launcher over the control socket. The plan advances on the game
 * thread, once a second, in [tick]; the socket only hands it over, stops it, or asks where it is.
 */
internal object ScriptPlans {
    private const val TICK_MS = 1_000L

    private var runner: PlanRunner? = null
    private var lastTick = 0L

    @Synchronized
    fun set(plan: ScriptPlan) {
        runner?.cancel()
        runner = PlanRunner(plan, EnginePlanHost)
        val timed = plan.timed.joinToString { "${it.step.script} every ${it.everyMinMinutes}-${it.everyMaxMinutes} min" }
        println("[ScriptPlans] running plan ${plan.name}: ${plan.steps.joinToString(" > ") { "${it.script} ${it.minMinutes}-${it.maxMinutes} min" }}" +
            (if (plan.repeat) ", repeating" else "") + (if (timed.isNotEmpty()) "; timed: $timed" else ""))
    }

    /** Ends the plan and the script it is running; false when there was none. */
    @Synchronized
    fun stop(): Boolean {
        val current = runner ?: return false
        current.cancel()
        runner = null
        EnginePlanHost.flushUsage(System.currentTimeMillis(), force = true)
        println("[ScriptPlans] plan ${current.plan.name} stopped")
        return true
    }

    /** `none`, or the plan's name, where it is, and the last problem, separated by `|`. */
    @Synchronized
    fun status(): String {
        val current = runner ?: return "none"
        return listOf(current.plan.name, current.describe(), current.problem.orEmpty()).joinToString("|") { it.replace('|', '/') }
    }

    private var sessionTask: PlanTask? = null
    private var sessionResult = "none"

    /** Logs the client out to the lobby, or back into the game; refused while a plan runs, which does its own. */
    @Synchronized
    fun session(logIn: Boolean): String {
        if (runner?.finished == false) return "busy: a plan is running"
        if (sessionTask != null) return "busy"
        sessionTask = if (logIn) LogInTask() else LogOutTask()
        sessionResult = if (logIn) "logging in" else "logging out"
        return sessionResult
    }

    @Volatile private var gameState = "unknown"
    @Volatile private var playerName = ""

    /** `in game`, `lobby` or `loading`, the player's name, and what the last [session] request came to, separated by `|`. */
    @Synchronized
    fun sessionStatus(): String = listOf(gameState, playerName, sessionResult).joinToString("|") { it.replace('|', '/') }

    private fun noteSession() {
        gameState = when (Bootstrap.client.mainState) {
            MainState.LOGGED_IN -> "in game"
            MainState.LOBBY_SCREEN -> "lobby"
            else -> "loading"
        }
        if (gameState == "in game") Bootstrap.client.loggedInPlayer.getPlayerName()?.takeIf { it.isNotBlank() }?.let { playerName = it }
    }

    @Synchronized
    fun tick() {
        noteSession()
        sessionTask?.let { task ->
            task.tick()
            task.outcome?.let { outcome ->
                sessionResult = outcome.failure?.let { "failed: $it" } ?: if (task is LogInTask) "logged in" else "logged out"
                println("[ScriptPlans] session: $sessionResult")
                sessionTask = null
            }
        }
        EnginePlanHost.tickTask()
        val now = System.currentTimeMillis()
        if (now - lastTick < TICK_MS) return
        lastTick = now
        val current = runner?.takeIf { !it.finished } ?: return
        current.tick()
        EnginePlanHost.flushUsage(now)
        if (current.finished) {
            println("[ScriptPlans] plan ${current.plan.name} finished")
            EnginePlanHost.flushUsage(now, force = true)
        }
    }
}

private object EnginePlanHost : PlanHost {
    private const val USAGE_FLUSH_MS = 60_000L

    private var task: PlanTask? = null
    private var outcome: TaskOutcome? = null
    private val usage = PlanUsage(File(System.getProperty("user.home"), ".projectx/plans/usage.json"))
    private var lastFlush = 0L
    private var player = "unknown"

    fun tickTask() {
        val running = task ?: return
        running.tick()
        running.outcome?.let {
            outcome = it
            task = null
        }
    }

    fun flushUsage(now: Long, force: Boolean = false) {
        if (!force && now - lastFlush < USAGE_FLUSH_MS) return
        lastFlush = now
        usage.flush()
    }

    private fun player(): String {
        Bootstrap.client.loggedInPlayer.getPlayerName()?.takeIf { it.isNotBlank() }?.let { player = it }
        return player
    }

    private fun today(): LocalDate = LocalDate.now(zone())

    override fun loggedIn(): Boolean = Bootstrap.client.mainState == MainState.LOGGED_IN

    override fun inLobby(): Boolean = Bootstrap.client.mainState == MainState.LOBBY_SCREEN

    override fun start(script: String, settings: Map<String, JsonPrimitive>): String? {
        val meta = EngineCommands.find(script) ?: return null
        if (!ScriptExecutor.isScriptRunning(meta.scriptClass)) {
            val instance = meta.scriptClass.getDeclaredConstructor().newInstance()
            if (instance is ConfigurableScript) {
                ScriptConfigStore.applyTo(instance)
                ScriptConfigStore.applyValues(instance, settings)
            }
            ScriptExecutor.activate(instance)
        }
        return meta.name.takeIf { ScriptExecutor.isScriptRunning(meta.scriptClass) }
    }

    private fun instanceOf(name: String): Script? = EngineCommands.find(name)?.let { ScriptExecutor.getScriptInstance(it.scriptClass) }

    override fun isRunning(name: String): Boolean = EngineCommands.find(name)?.let { ScriptExecutor.isScriptRunning(it.scriptClass) } == true

    override fun safeToStop(name: String): Boolean = instanceOf(name)?.let(StopGuards::safeToStop) ?: true

    override fun stop(name: String) {
        val meta = EngineCommands.find(name) ?: return
        val instance = ScriptExecutor.getScriptInstance(meta.scriptClass) ?: return
        RunReports.markStop(meta.scriptClass, RunEnd.QUEUE)
        instance.stop()
    }

    override fun startTask(task: TaskKind) {
        this.task?.stop()
        outcome = null
        this.task = when (task) {
            is TaskKind.Preset -> PresetTask(task.number)
            TaskKind.LogOut -> LogOutTask()
            TaskKind.LogIn -> LogInTask()
        }
    }

    override fun taskOutcome(): TaskOutcome? = outcome.takeIf { task == null }

    override fun cancelTask() {
        task?.stop()
        task = null
        outcome = null
    }

    override fun usedToday(script: String): Long = usage.used(player(), script, today())

    override fun addUsage(script: String, millis: Long) = usage.add(player(), script, millis, today())

    override fun notify(title: String, message: String) = showNotification(title, message)

    override fun now(): Long = System.currentTimeMillis()

    override fun zone(): ZoneId = ZoneId.systemDefault()

    override fun random(): Double = ThreadLocalRandom.current().nextDouble()
}
