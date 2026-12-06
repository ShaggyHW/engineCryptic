package com.projectx.game.bootstrap

import com.projectx.game.collision.CollisionMap
import com.projectx.BuildInfo
import com.projectx.game.combat.CombatBridge
import com.projectx.game.hooks.HookManager
import com.projectx.game.hooks.impl.ServerProtDispatchCapture
import com.projectx.game.input.InputRecorder
import com.projectx.game.memory.Funchook
import com.projectx.game.memory.NativeAccess
import com.projectx.util.Configuration
import com.projectx.game.net.PacketLogger
import com.projectx.game.net.packetlog.PacketRecorder
import com.projectx.game.net.packetlog.PacketUploadRunner
import com.projectx.game.nxt.Client
import com.projectx.game.nxt.GamevalCoverage
import com.projectx.game.nxt.OffsetCoverage
import com.projectx.markers.TileMarkerStore
import com.projectx.mcp.McpServer
import com.projectx.store.Entitlements
import com.projectx.store.Instances
import com.projectx.store.RareDrops
import com.projectx.store.RunReports
import com.projectx.quest.data.QuestLibrary
import com.projectx.quest.solver.registerExampleSolvers
import com.projectx.script.ScriptExecutor
import com.projectx.ui.backend.native.LiveTextures
import com.projectx.ui.backend.native.StringAllocator
import com.projectx.ui.compose.OverlayHost
import com.projectx.util.EngineLog
import org.jetbrains.skia.impl.Managed
import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.type.data.VarBitType
import java.lang.foreign.MemorySegment
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import world.gregs.voidps.cache.ClientCacheDirs
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.RejectedExecutionException

object Bootstrap {
    val lock = Any()
    lateinit var client: Client
    private var clientAttached = false

    /** Set during [shutdown] so the hot hooks become pure passthroughs before the hooks are removed. */
    @Volatile
    var stopping = false

    /**
     * Resolve the live NXT client cache dir. `RS_CACHE_DIR` (exported by the projectx launcher per
     * server mode) is authoritative; otherwise probe the known launcher locations and pick the first
     * that actually holds a cache. The injected engine runs inside rs2client whose HOME the launcher
     * redirects to its data dir, so the cache lands at `$HOME/Jagex/RuneScape`.
     */
    private fun resolveCacheDir(): Path {
        System.getenv("RS_CACHE_DIR")?.let {
            println("[Cache] cache dir = $it (RS_CACHE_DIR)")
            return Paths.get(it)
        }
        val candidates = ClientCacheDirs.candidates()
        val chosen = candidates.firstOrNull { ClientCacheDirs.holdsCache(Paths.get(it)) } ?: candidates.first()
        println("[Cache] cache dir = $chosen (probed; RS_CACHE_DIR unset)")
        return Paths.get(chosen)
    }

    @JvmStatic
    fun initialize(baseAddr: Long) {
        synchronized(lock) {
            // Attach first: the offset table is chosen from the client image, and the first offset
            // anything reads fixes that choice for the whole engine load.
            println("Initializing native access at base address 0x${baseAddr.toString(16)}")
            NativeAccess.init(MemorySegment.ofAddress(baseAddr).reinterpret(0x2000000L))

            QuestLibrary.warm()

            Entitlements.start()
            Instances.start()
            RunReports.start()
            RareDrops.start()
            ScriptExecutor.loadScripts()
            println("[ok] loadScripts() completed. Found: ${ScriptExecutor.scripts.size} scripts")

            // READ-ONLY: this is the live NXT client's own cache, open in another process. Writing it
            // (even the journal_mode=WAL pragma) corrupts the indices the client has open and forces a
            // re-download next launch. The server, which owns its cache, opens it read-write.
            Cache.init(resolveCacheDir(), readOnly = true)
            VarBitType.loadBaseVarMap()
            GamevalCoverage.report()
            OffsetCoverage.reportCurrentPlatform()

            client = Client.getClient(NativeAccess.BASE_ADDR.reinterpret(0x2000000L))
            println("Attached to base client address: 0x${client.ptr.address().toString(16)}")
            println("Game state: ${client.mainState}")
            println("Logged In Player: 0x${client.loggedInPlayer.ptr.address().toString(16)}")
            println("Player Var Domain: 0x${client.playerVarDomain.ptr.address().toString(16)}")

            CombatBridge.bind()

            PacketLogger.init()
            if (Configuration.config.packetLogEnabled) PacketRecorder.requestStart()
            if (Configuration.config.packetLogUploadEnabled) PacketUploadRunner.start()

            println("Parsing and applying hooks...")
            HookManager.parseAndApplyHooks(NativeAccess.BASE_ADDR)
            ServerProtDispatchCapture.install()

            registerExampleSolvers()

            println("Project X successfully initialized - build ${BuildInfo.VERSION}. (MCP server disabled - enable from Settings tab)")
        }
    }

    /**
     * Full engine teardown so this classloader can be dropped and a rebuilt jar reloaded. ORDERING
     * IS CRASH-SENSITIVE: stop the game from calling engine code FIRST (hooks), quiesce, THEN tear
     * down native ImGui and stop threads. Doing ImGui/thread teardown while hooks are still live
     * lets the render/main-logic thread execute dead upcall stubs -> SIGSEGV.
     */
    // Only when this engine loaded kotlinx itself, under a supervisor without shared libraries: shared ones carry on
    // into the next engine. Skiko's FrameWatcher keeps a delay pending for as long as the process lives. Each pending
    // delay makes the delay executor's half of Dispatchers.shutdown() drop it and throw before the worker threads are
    // stopped, so shutdown is tried again until it gets through. On its own thread with a time limit, so a worker stuck
    // in blocking I/O cannot hold up the unload.
    @OptIn(DelicateCoroutinesApi::class)
    private fun stopCoroutineThreads() {
        if (Dispatchers::class.java.classLoader !== Bootstrap::class.java.classLoader) return
        fun shutdownAll() {
            repeat(COROUTINE_SHUTDOWN_ATTEMPTS) {
                try {
                    Dispatchers.shutdown()
                    return
                } catch (_: RejectedExecutionException) {
                }
            }
            println("[Engine] coroutine threads did not stop: delays were still pending")
        }
        val stopper = Thread(::shutdownAll, "projectx-coroutine-shutdown").apply { isDaemon = true }
        stopper.start()
        stopper.join(COROUTINE_SHUTDOWN_WAIT_MS)
        if (stopper.isAlive) println("[Engine] coroutine threads are still finishing work after ${COROUTINE_SHUTDOWN_WAIT_MS}ms")
    }

    private const val COROUTINE_SHUTDOWN_ATTEMPTS = 100
    private const val COROUTINE_SHUTDOWN_WAIT_MS = 5000L

    // Skia's reference cleaner thread runs until stopped, and Skia offers no public way to stop it. Interrupting it ends
    // its wait at once instead of after up to a minute. Only this engine's own: under shared libraries the thread
    // belongs to them and keeps cleaning for the next engine, and an engine that never drew with Skia has none.
    private fun stopSkiaCleaner() {
        val engine = Bootstrap::class.java.classLoader
        val thread = Thread.getAllStackTraces().keys
            .firstOrNull { it.name == SKIA_CLEANER_THREAD && it.javaClass.classLoader === engine } ?: return
        val cleaner = Managed::class.java.getDeclaredField("CLEANER").apply { isAccessible = true }.get(null)
        cleaner.javaClass.getDeclaredMethod("stop").apply { isAccessible = true }.invoke(cleaner)
        // Its loop does not catch the interrupt, so it would log the InterruptedException as it ends.
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> }
        thread.interrupt()
    }

    private const val SKIA_CLEANER_THREAD = "Reference Cleaner"

    // JDK threads that outlive the engine, such as Swing's TimerQueue, take the context classloader of the engine thread
    // that first needed them, and would keep this engine's classloader alive for the rest of the process.
    private fun releaseContextClassLoaders() {
        val engine = Bootstrap::class.java.classLoader
        for (thread in Thread.getAllStackTraces().keys) {
            if (thread.contextClassLoader === engine) thread.contextClassLoader = engine.parent
        }
    }

    @JvmStatic
    fun shutdown() {
        stopping = true
        // 1. Let the hot hooks (main-logic + render) become passthrough across a few frames.
        runCatching { Thread.sleep(120) }
        // 2. Uninstall every funchook hook and put back every swapped function pointer - the game's
        //    functions run unhooked from here on.
        runCatching { Funchook.uninstall() }
        runCatching { HookManager.restoreSlotHooks() }
        // 3. Barrier on the lock (drain an in-flight main-logic hook) + let the patch settle.
        synchronized(lock) {}
        runCatching { Thread.sleep(50) }
        // 4. Free the funchook instance. (Native ImGui + GL textures are deliberately LEFT resident:
        //    the game's GL context is unchanged across a reload, and a fresh engine reuses the
        //    existing ImGui context - ProjectX_ImGui_Init is idempotent. Destroying + recreating the
        //    GL backend here broke texture (re)creation on the reloaded engine, so we don't.)
        runCatching { Funchook.destroy(MemorySegment.NULL) }
        // 5. Stop engine-owned threads / resources (order not crash-sensitive once hooks are off).
        //    The recorder closes here rather than earlier: past the lock barrier with hooks uninstalled, the
        //    game thread can no longer reach its database, so this thread has it exclusively and can flush the
        //    queued tail and stamp the session end instead of abandoning both.
        runCatching { InputRecorder.shutdown() }
        // ⛔ The capture agent is NOT stopped here. It is a separate process whose whole job is to
        // outlive this one, and a hot reload is not a reason to give up on an unsent session.
        runCatching { PacketRecorder.shutdown() }
        runCatching { McpServer.stop() }
        runCatching { StringAllocator.shutdown() }
        runCatching { TileMarkerStore.stopFlusher() }
        runCatching { CollisionMap.stop() }
        runCatching { OverlayHost.dispose() }
        runCatching { RunReports.close() }
        runCatching { RareDrops.close() }
        runCatching { Entitlements.stop() }
        runCatching { ScriptExecutor.stopAll() }
        runCatching { ScriptExecutor.stopInternalTasks() }
        runCatching { Instances.release() }
        runCatching { EngineThreads.shutdownAll() }
        runCatching { PacketLogger.close() }
        // 6. LAST: free every per-engine-load native allocation (hook upcall stubs, funchook slots,
        //    UI/DoAction buffers). Done only after hooks are off AND every engine thread/script is
        //    stopped, so nothing can read/write or allocate from the arena while it's being closed.
        //    Releasing the upcall stubs drops the MethodHandles bound to the hook methods, letting
        //    this classloader's metaspace be reclaimed (verified by the supervisor's WeakReference).
        // The old engine's textures and coroutine threads would otherwise keep its classloader alive.
        runCatching { LiveTextures.releaseAll() }.onFailure { println("[Engine] releasing textures failed: $it") }
        runCatching { stopCoroutineThreads() }.onFailure { println("[Engine] stopping coroutine threads failed: $it") }
        runCatching { stopSkiaCleaner() }.onFailure { println("[Engine] stopping Skia's cleaner failed: $it") }
        runCatching { releaseContextClassLoaders() }
        runCatching { NativeAccess.teardown() }
        println("Project X engine torn down (was build ${runCatching { BuildInfo.VERSION }.getOrDefault("?")})")
        // 7. Detach the log redirect last, so everything above still reaches this load's log file.
        runCatching { EngineLog.close() }
    }
}