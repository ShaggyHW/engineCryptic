package com.projectx.mcp.tools

import com.projectx.script.ConfigurableScript
import com.projectx.script.ScriptConfigStore
import com.projectx.script.ScriptExecutor
import com.projectx.script.ScriptMetadata
import com.projectx.store.RunEnd
import com.projectx.store.RunReports
import com.projectx.store.StartRefusal
import com.projectx.store.StartRefusal.Reason
import com.projectx.store.StoreNotices
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * GENERIC (keep). Lifecycle control for discovered scripts: list them with their running/runtime state,
 * and start / stop / restart one by name. Lets an agent automate a script and recover it from a stuck
 * state (restart re-instantiates it, reapplying saved config and resetting its state machine) without a
 * client restart. Mutations run on the game tick (via safeJsonCall) so they never race the tick loop.
 */
object ScriptTools {

    fun register(server: Server): Int {
        registerListScripts(server)
        registerReloadScripts(server)
        registerStarting(server, "start_script", "Instantiate a discovered script by name, apply its saved config, and activate it. No-op if already running. Waits up to 10 s while the store confirms access or this client claims an instance: \"started\", \"refused: <reason>\" once the store has said no, or \"pending\" while it is still checking (the script then starts by itself).") { start(it) }
        registerControl(server, "stop_script", "Stop a running script by name (also stops its parallel/child scripts).") { stop(it) }
        registerStarting(server, "restart_script", "Stop then immediately re-start a script by name - the way to recover a stuck script and pick up fresh config without reinjecting. Waits for the store the way start_script does.") { restart(it) }
        return 5
    }

    /** "Name (local)" or "Name (store)" picks that copy; a bare name prefers the developer's own local build. */
    fun findMeta(query: String): ScriptMetadata? {
        val raw = query.trim()
        val wantLocal = when {
            raw.endsWith(LOCAL_SUFFIX, ignoreCase = true) -> true
            raw.endsWith(STORE_SUFFIX, ignoreCase = true) -> false
            else -> null
        }
        val q = if (wantLocal == null) raw else raw.substringBeforeLast('(').trim()
        val all = ScriptExecutor.scripts.values
            .filter { wantLocal == null || ScriptExecutor.isLocal(it.scriptClass) == wantLocal }
            .sortedByDescending { ScriptExecutor.isLocal(it.scriptClass) }
        return all.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.scriptClass.simpleName.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    private const val LOCAL_SUFFIX = "(local)"
    private const val QUEUED = "queued"
    private const val START_WAIT_MS = 10_000L
    private const val START_POLL_MS = 100L
    private const val STORE_SUFFIX = "(store)"

    private fun start(meta: ScriptMetadata): String {
        if (ScriptExecutor.isScriptRunning(meta.scriptClass)) return "already_running"
        activateFresh(meta)
        return if (ScriptExecutor.isScriptRunning(meta.scriptClass)) "started" else QUEUED
    }

    private fun activateFresh(meta: ScriptMetadata) {
        val instance = meta.scriptClass.getDeclaredConstructor().newInstance()
        if (instance is ConfigurableScript) ScriptConfigStore.applyTo(instance)
        ScriptExecutor.activate(instance)
    }

    private fun stop(meta: ScriptMetadata): String {
        val instance = ScriptExecutor.getScriptInstance(meta.scriptClass) ?: return "not_running"
        RunReports.markStop(meta.scriptClass, RunEnd.MANUAL)
        instance.stop()
        return "stopped"
    }

    private fun restart(meta: ScriptMetadata): String {
        RunReports.markStop(meta.scriptClass, RunEnd.MANUAL)
        ScriptExecutor.getScriptInstance(meta.scriptClass)?.stop()
        activateFresh(meta)
        return if (ScriptExecutor.isScriptRunning(meta.scriptClass)) "restarted" else QUEUED
    }

    /**
     * A start the store hasn't cleared yet is queued, not refused: this client claims an instance, or the store
     * re-checks access, in the background and the script starts once it may. Watches for that off the game thread.
     */
    private fun settle(meta: ScriptMetadata, before: StartRefusal?, started: String): String {
        val deadline = System.currentTimeMillis() + START_WAIT_MS
        var retried = false
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(START_POLL_MS)
            if (onGameTick { ScriptExecutor.isScriptRunning(meta.scriptClass) }) return started
            val notice = StoreNotices.refusal?.takeIf { it !== before && it.script == meta.name } ?: continue
            when (verdict(notice.reason)) {
                StartVerdict.KEEP_WAITING -> continue
                StartVerdict.START_AGAIN -> if (!retried) {
                    retried = true
                    onGameTick { if (!ScriptExecutor.isScriptRunning(meta.scriptClass)) activateFresh(meta) }
                }
                StartVerdict.REFUSED -> return "refused: ${notice.reason.name.lowercase()}"
            }
        }
        return "pending"
    }

    private fun registerListScripts(server: Server) {
        server.addTool(
            name = "list_scripts",
            description = "Purpose: Enumerate every discovered @ScriptDescription script with its running state and runtime. || Returns: envelope + items[] {name, class, version, author, running, runtime}. || Inputs: none. || Use cases: 'Is the Dungeoneering Bot running?', 'What scripts can I start?'. || Related: start_script/stop_script/restart_script, script_status.",
            inputSchema = ToolSchema(properties = buildJsonObject { }, required = emptyList()),
        ) {
            safeJsonCall("list_scripts") { _ ->
                putJsonArray("items") {
                    for (meta in ScriptExecutor.scripts.values.sortedBy { it.name }) {
                        val running = ScriptExecutor.isScriptRunning(meta.scriptClass)
                        addJsonObject {
                            put("name", meta.name)
                            put("class", meta.scriptClass.name)
                            put("local", ScriptExecutor.isLocal(meta.scriptClass))
                            put("version", meta.version)
                            put("author", meta.author)
                            put("running", running)
                            put("runtime", ScriptExecutor.getScriptRuntimeFormatted(meta.scriptClass) ?: "")
                        }
                    }
                }
            }
        }
    }

    private fun registerReloadScripts(server: Server) {
        server.addTool(
            name = "reload_scripts",
            description = "Purpose: Re-scan ~/.projectx/scripts/*.jar (store installs), ~/.projectx/scripts/dev (the developer's own local builds) and the project classpath for @ScriptDescription scripts, picking up a freshly-built script jar WITHOUT reinjecting the engine - the MCP equivalent of the ScriptsTab 'Reload scripts' button. A running script keeps its OLD code until restarted, so the hot-reload cycle is stop_script -> reload_scripts -> start_script. || Returns: envelope + {count, items[] {name, running}}. || Inputs: none. || Related: stop_script, start_script, restart_script, list_scripts.",
            inputSchema = ToolSchema(properties = buildJsonObject { }, required = emptyList()),
        ) {
            safeJsonCall("reload_scripts") { _ ->
                ScriptExecutor.loadScripts()
                put("count", ScriptExecutor.scripts.size)
                putJsonArray("items") {
                    for (meta in ScriptExecutor.scripts.values.sortedBy { it.name }) {
                        addJsonObject {
                            put("name", meta.name)
                            put("local", ScriptExecutor.isLocal(meta.scriptClass))
                            put("running", ScriptExecutor.isScriptRunning(meta.scriptClass))
                        }
                    }
                }
            }
        }
    }

    internal enum class StartVerdict { KEEP_WAITING, START_AGAIN, REFUSED }

    /** What a store notice about a queued start means; "start again" is the store saying yes but leaving it to the player. */
    internal fun verdict(reason: Reason): StartVerdict = when (reason) {
        Reason.CHECKING, Reason.INSTANCE_CHECKING -> StartVerdict.KEEP_WAITING
        Reason.CONFIRMED, Reason.INSTANCE_READY -> StartVerdict.START_AGAIN
        else -> StartVerdict.REFUSED
    }

    private fun registerStarting(server: Server, tool: String, purpose: String, action: (ScriptMetadata) -> String) {
        server.addTool(
            name = tool,
            description = "Purpose: $purpose || Returns: envelope + {name, class, running, runtime, result}. || Inputs: `name` (required) - the script's display name, simple class name, or a substring. || Related: list_scripts.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("name") {
                        put("type", "string")
                        put("description", "Script display name, simple class name, or a name substring.")
                    }
                },
                required = listOf("name"),
            ),
        ) { request ->
            safeJsonCallAsync(tool) { _ ->
                val query = request.arguments?.get("name")?.jsonPrimitive?.content
                    ?: throw BadRequest("missing 'name'")
                val meta = onGameTick { findMeta(query) } ?: throw BadRequest("no script matches '$query'")
                val before = StoreNotices.refusal
                val first = onGameTick { action(meta) }
                val result = if (first == QUEUED) settle(meta, before, if (tool == "restart_script") "restarted" else "started") else first
                put("name", meta.name)
                put("class", meta.scriptClass.name)
                put("result", result)
                onGameTick {
                    put("running", ScriptExecutor.isScriptRunning(meta.scriptClass))
                    put("runtime", ScriptExecutor.getScriptRuntimeFormatted(meta.scriptClass) ?: "")
                }
            }
        }
    }

    private fun registerControl(server: Server, tool: String, purpose: String, action: (ScriptMetadata) -> String) {
        server.addTool(
            name = tool,
            description = "Purpose: $purpose || Returns: envelope + {name, class, running, runtime, result}. || Inputs: `name` (required) - the script's display name, simple class name, or a substring. || Related: list_scripts.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("name") {
                        put("type", "string")
                        put("description", "Script display name, simple class name, or a name substring.")
                    }
                },
                required = listOf("name"),
            ),
        ) { request ->
            safeJsonCall(tool) { _ ->
                val query = request.arguments?.get("name")?.jsonPrimitive?.content
                    ?: throw BadRequest("missing 'name'")
                val meta = findMeta(query) ?: throw BadRequest("no script matches '$query'")
                val result = action(meta)
                put("name", meta.name)
                put("class", meta.scriptClass.name)
                put("result", result)
                put("running", ScriptExecutor.isScriptRunning(meta.scriptClass))
                put("runtime", ScriptExecutor.getScriptRuntimeFormatted(meta.scriptClass) ?: "")
            }
        }
    }
}
