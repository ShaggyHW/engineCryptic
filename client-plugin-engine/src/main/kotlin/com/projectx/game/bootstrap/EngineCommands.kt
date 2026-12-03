package com.projectx.game.bootstrap

import com.projectx.scheduler.ScriptPlan
import com.projectx.scheduler.ScriptPlans
import com.projectx.script.ConfigurableScript
import com.projectx.script.ScriptConfigStore
import com.projectx.script.ScriptExecutor
import com.projectx.script.ScriptMetadata
import com.projectx.script.Script
import com.projectx.script.api.hopToWorld
import com.projectx.store.RunEnd
import com.projectx.store.RunReports
import java.util.Base64

/**
 * The control-socket commands only the engine can answer, for a launcher driving an unattended
 * client: which scripts this client has, start one, stop it, hop a world, run a plan of them, or describe one's settings.
 *
 * Separate from the MCP tools that do the same things because the MCP server is off unless someone
 * turns it on (see [Bootstrap]), and a scheduler cannot ask a user to turn anything on. The socket
 * is already there, already per-pid, and already how the launcher injects.
 *
 * One line in, one line out. A script is named by its `@ScriptDescription` name, which is what the
 * launcher lists to the user, and matching ignores case so a name typed into a rotation still finds
 * it.
 */
object EngineCommands {

    fun run(line: String): String {
        val verb = line.substringBefore(' ').uppercase()
        val argument = line.substringAfter(' ', "").trim()
        return runCatching {
            when (verb) {
                "SCRIPTS" -> scripts()
                "START" -> start(argument)
                "STOP" -> stop(argument)
                "RUNNING" -> running()
                "WORLD" -> world(argument)
                "PLAN" -> plan(argument)
                "SESSION" -> session(argument)
                "CONFIG" -> config(argument)
                else -> "ERR unknown command: $verb"
            }
        }.getOrElse { "ERR ${it::class.java.simpleName}: ${it.message}" }
    }

    /** Every script this client has, as `name|running`, so a launcher can offer the real library. */
    private fun scripts(): String {
        val all = ScriptExecutor.scripts.values
        if (all.isEmpty()) return "OK 0"
        val rows = all.joinToString(";") { "${it.name}|${ScriptExecutor.isScriptRunning(it.scriptClass)}" }
        return "OK ${all.size} $rows"
    }

    private fun running(): String {
        val live = ScriptExecutor.scripts.values.filter { ScriptExecutor.isScriptRunning(it.scriptClass) }
        return "OK ${live.size}" + if (live.isEmpty()) "" else " " + live.joinToString(";") { it.name }
    }

    private fun start(name: String): String {
        if (name.isEmpty()) return "ERR START needs a script name"
        val meta = find(name) ?: return "ERR no script named $name"
        if (ScriptExecutor.isScriptRunning(meta.scriptClass)) return "OK already running ${meta.name}"
        val instance = meta.scriptClass.getDeclaredConstructor().newInstance()
        if (instance is ConfigurableScript) ScriptConfigStore.applyTo(instance)
        ScriptExecutor.activate(instance)
        return "OK started ${meta.name}"
    }

    private fun stop(name: String): String {
        if (name.isEmpty()) return "ERR STOP needs a script name"
        val meta = find(name) ?: return "ERR no script named $name"
        val instance = ScriptExecutor.getScriptInstance(meta.scriptClass) ?: return "OK not running ${meta.name}"
        RunReports.markStop(meta.scriptClass, RunEnd.MANUAL)
        instance.stop()
        return "OK stopped ${meta.name}"
    }

    /**
     * The hop drives the world switcher over several ticks, so it runs as a one-shot script and this
     * answers as soon as it is under way. A caller that needs to know it landed watches the world.
     */
    private fun world(argument: String): String {
        val world = argument.toIntOrNull() ?: return "ERR WORLD needs a world number"
        if (ScriptExecutor.isScriptRunning(WorldHop::class.java)) return "ERR already hopping"
        ScriptExecutor.activate(WorldHop(world))
        return "OK hopping to $world"
    }

    private class WorldHop(private val world: Int) : Script() {
        override suspend fun loop() {
            runCatching { hopToWorld(world) }.onFailure { println("[WORLD HOPPER] $it") }
            stop()
        }
    }

    /**
     * `PLAN SET <base64 json>` runs a [ScriptPlan] in place of any other, `PLAN STOP` ends it and its script, and
     * `PLAN STATUS` says where it is. The plan is base64 so it stays on one line.
     */
    private fun plan(argument: String): String {
        val sub = argument.substringBefore(' ').uppercase()
        val rest = argument.substringAfter(' ', "").trim()
        return when (sub) {
            "SET" -> {
                val json = runCatching { String(Base64.getDecoder().decode(rest), Charsets.UTF_8) }.getOrNull()
                    ?: return "ERR PLAN SET needs a base64 plan"
                ScriptPlan.parse(json).fold(
                    onSuccess = { ScriptPlans.set(it); "OK running plan ${it.name}" },
                    onFailure = { "ERR ${it.message}" },
                )
            }
            "STOP" -> if (ScriptPlans.stop()) "OK plan stopped" else "OK no plan"
            "STATUS" -> "OK ${ScriptPlans.status()}"
            else -> "ERR PLAN takes SET, STOP or STATUS"
        }
    }

    /**
     * `SESSION LOGIN` / `SESSION LOGOUT` enter the game from the lobby or leave for it; `SESSION STATUS` says where the
     * client is, who is logged in, and how the last request went.
     */
    private fun session(argument: String): String = when (argument.uppercase()) {
        "LOGIN" -> "OK ${ScriptPlans.session(logIn = true)}"
        "LOGOUT" -> "OK ${ScriptPlans.session(logIn = false)}"
        "STATUS" -> "OK ${ScriptPlans.sessionStatus()}"
        else -> "ERR SESSION takes LOGIN, LOGOUT or STATUS"
    }

    /**
     * `CONFIG <script>`: the script's settings with the values the player saved, as base64 JSON so it stays on one line.
     * A launcher draws them to set a script up for a step of a plan.
     */
    private fun config(name: String): String {
        if (name.isEmpty()) return "ERR CONFIG needs a script name"
        val meta = find(name) ?: return "ERR no script named $name"
        val instance = meta.scriptClass.getDeclaredConstructor().newInstance()
        if (instance is ConfigurableScript) ScriptConfigStore.applyTo(instance)
        val fields = ScriptConfigStore.describe(instance).toString()
        return "OK ${meta.name}|${Base64.getEncoder().encodeToString(fields.toByteArray(Charsets.UTF_8))}"
    }

    internal fun find(name: String): ScriptMetadata? {
        val all = ScriptExecutor.scripts.values
        return all.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: all.firstOrNull { it.scriptClass.simpleName.equals(name, ignoreCase = true) }
            ?: all.firstOrNull { it.name.contains(name, ignoreCase = true) }
    }
}
