package com.projectx.traversal.nodes

import com.projectx.script.ScriptExecutor
import com.projectx.script.api.ServerTick
import com.projectx.script.api.isLoggedIn
import com.projectx.script.api.varps
import com.projectx.script.event.Event
import com.projectx.script.event.impl.Varp
import com.projectx.util.FeatureIds
import world.gregs.voidps.gameval.Gameval
import kotlin.math.abs

/**
 * Double Surge's and Double Escape's charges, read from the game's own cooldown varps, in server ticks. A cast with
 * both charges up stamps CHARGE2_START / CHARGE2_END; a cast that spends the last charge stamps START / END (END = when
 * the first charge is back) and moves CHARGE2_END on. So at tick T: no charge before END, one before CHARGE2_END, else
 * two. Only the second pair reaches the action bar, which is why the readout says "ready" while one charge is out.
 *
 * No var holds the current tick: a START varp rising to a new value is stamped with the tick it arrives in, so its value
 * minus [ServerTick.count] there is the offset between the two clocks. Unknown until a Surge, Escape or Bladed Dive cast
 * has been seen since the engine attached. The tick count stops while logged out, so after a relog the offset runs
 * behind until the next cast: a charge reads as back a little late, never early.
 */
object SurgeCharges {
    enum class Hop(internal val prefix: String, internal val unlockVarbit: String) {
        SURGE("combatv2_cooldown_magic_surge", "dino_agility_double_surge_unlocked"),
        ESCAPE("combatv2_cooldown_ranged_escape", "dino_agility_double_escape_unlocked"),
    }

    private class HopVars(val start: Int, val end: Int, val charge2Start: Int, val charge2End: Int, val unlock: Int)

    private class Ids(val hops: Map<Hop, HopVars>, val starts: IntArray)

    private const val DIVE_START = "combatv2_cooldown_attack_bladed_dive_start"

    private val ids = FeatureIds("SurgeCharges") {
        val hops = Hop.entries.associateWith { hop ->
            HopVars(
                start = varp("${hop.prefix}_start"),
                end = varp("${hop.prefix}_end"),
                charge2Start = varp("${hop.prefix}_charge2_start"),
                charge2End = varp("${hop.prefix}_charge2_end"),
                unlock = Gameval.requireId(Gameval.VARBIT, hop.unlockVarbit),
            )
        }
        val starts = intArrayOf(
            hops.getValue(Hop.SURGE).start, hops.getValue(Hop.SURGE).charge2Start, varp(DIVE_START),
            hops.getValue(Hop.ESCAPE).start, hops.getValue(Hop.ESCAPE).charge2Start,
        )
        Ids(hops, starts)
    }

    private fun varp(name: String): Int = Gameval.requireId(Gameval.VAR_PLAYER, name)

    @Volatile
    private var offset = Long.MIN_VALUE
    private val last = IntArray(5) { Int.MIN_VALUE }

    @Volatile
    private var installed = false

    @Volatile
    internal var tick: () -> Long = { ServerTick.count }

    private val observer: (Event) -> Unit = { event -> if (event is Varp) onVarp(event.id, event.newValue, tick()) }

    /** Starts reading the var changes; called every frame, so the clock is set from the first cast seen. */
    internal fun install() {
        if (installed) return
        installed = true
        ScriptExecutor.addEventObserver(observer)
    }

    /**
     * A varp write at server tick [serverTick]. Only a START that rises sets the clock: the login re-sends old stamps
     * (unchanged, or first seen), which say nothing about now.
     */
    internal fun onVarp(id: Int, value: Int, serverTick: Long) {
        val starts = ids.get()?.starts ?: return
        val slot = starts.indexOf(id)
        if (slot < 0) return
        val previous: Int
        synchronized(last) {
            previous = last[slot]
            last[slot] = value
        }
        if (previous == Int.MIN_VALUE || value <= previous || serverTick <= 0) return
        val known = offset
        val fresh = value - serverTick
        // The write is read in its tick or the next: of two that close, the smaller, so a charge reads as back late rather than early.
        offset = if (known != Long.MIN_VALUE && abs(fresh - known) <= 1) minOf(known, fresh) else fresh
    }

    /**
     * Takes the START varps as they are now for any not seen yet, so the next cast is told from them even when the engine
     * attached mid-session. Only logged in: a logged-out read is 0, and the login's old stamps would then read as casts.
     */
    private fun seed() {
        val starts = ids.get()?.starts ?: return
        if (!runCatching { isLoggedIn() }.getOrDefault(false)) return
        synchronized(last) {
            for (i in starts.indices) if (last[i] == Int.MIN_VALUE) last[i] = varps.getVar(starts[i])
        }
    }

    /** The server tick in the varps' count, or -1 before a cast has set the clock. */
    internal fun nowTick(): Long {
        seed()
        val known = offset
        val t = tick()
        return if (known == Long.MIN_VALUE || t <= 0) -1 else t + known
    }

    /** [hop]'s second charge is unlocked. */
    fun doubled(hop: Hop): Boolean {
        val vars = ids.get()?.hops?.get(hop) ?: return false
        return runCatching { varps.getVarBit(vars.unlock) == 1 }.getOrDefault(false)
    }

    /** [hop]'s charges up now (0-2), or -1 when unknown: no second charge, or the clock not set yet. */
    fun ready(hop: Hop = Hop.SURGE): Int {
        val vars = ids.get()?.hops?.get(hop) ?: return -1
        if (!doubled(hop)) return -1
        val t = nowTick()
        if (t < 0) return -1
        return charges(t, varps.getVar(vars.end), varps.getVar(vars.charge2End))
    }

    /** Charges up at tick [t]: none before END, one before CHARGE2_END, else two. */
    internal fun charges(t: Long, end: Int, charge2End: Int): Int = if (t < end) 0 else if (t < charge2End) 1 else 2

    /** [hop]'s two START varps now (START, CHARGE2_START): every cast that goes changes one of them. */
    internal fun starts(hop: Hop): IntArray? {
        val vars = ids.get()?.hops?.get(hop) ?: return null
        return intArrayOf(varps.getVar(vars.start), varps.getVar(vars.charge2Start))
    }

    /** Ticks until both of [hop]'s charges are up (0 when they are), or -1 when unknown. */
    fun ticksUntilBoth(hop: Hop = Hop.SURGE): Long {
        val vars = ids.get()?.hops?.get(hop) ?: return -1
        if (!doubled(hop)) return -1
        val t = nowTick()
        if (t < 0) return -1
        return maxOf(0L, varps.getVar(vars.charge2End) - t)
    }

    internal fun offset(): Long = offset

    internal fun resetForTests() {
        offset = Long.MIN_VALUE
        synchronized(last) { last.fill(Int.MIN_VALUE) }
    }
}
