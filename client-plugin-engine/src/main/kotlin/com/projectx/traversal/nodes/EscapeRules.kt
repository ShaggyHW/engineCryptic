package com.projectx.traversal.nodes

import com.projectx.traversal.hops.HopModel
import com.projectx.traversal.local.LocalNav
import com.projectx.traversal.local.ServerWalk
import world.gregs.voidps.type.Direction
import world.gregs.voidps.type.Tile
import kotlin.math.abs

/**
 * Escape as a third client-placed hop: it moves the player [HopModel.ESCAPE_RANGE] tiles straight back from the way
 * they face, so the walker casts it where the player already faces away from the way on, or turns them round first
 * with a walk click behind. Surge and Escape share a global cooldown. The evidence behind every constant is in
 * END_AWARE_HOPS §40 and A.20.
 */
internal object EscapeRules {
    /** Steps a client escape must gain away from the walk's end (a straight 7-tile escape gains 7). */
    const val ESCAPE_MIN_GAIN = 6

    /**
     * With both charges up, a Surge needs to gain only this, not [HopRules.SURGE_MIN_GAIN]: the second charge stays for
     * a better spot, and a charge kept at two of two does not recharge, so holding it costs the recharge time.
     */
    const val SPARE_SURGE_MIN_GAIN = 5

    /** With both Escape charges up, an Escape needs to gain only this, not [ESCAPE_MIN_GAIN]. */
    const val SPARE_ESCAPE_MIN_GAIN = 4

    /** After either of Surge and Escape the other goes no sooner than this many ticks on. */
    const val SURGE_ESCAPE_GCD_TICKS = 2

    /** A click this far into the tick or later reaches the server in the next one. */
    const val LATE_IN_TICK_MS = 480L

    /** Past the shared cooldown's end before the other hop is sent. */
    const val GCD_MARGIN_MS = 50L

    /** Farther than this from the walk's first tile, the step before it has not moved the player yet. */
    const val TAKE_OFF_TILES = 8

    /** The take-off hold gives up this long after the walk began. */
    const val TAKE_OFF_WAIT_MS = 8_000L

    /** A turned escape's two clicks must reach the server in one tick: the walk click goes out by this far into it. */
    const val ESCAPE_TURN_START_MS = 350L

    /** Two escapes a tick apart: the second does not move the player. Three ticks between sends keeps them two apart. */
    const val ESCAPE_REPEAT_MS = 1_800L

    /** A Dive sent this soon after an Escape sends the Surge after it backwards, toward where it dove from. */
    const val DIVE_AFTER_ESCAPE_BACK_MS = 5_000L

    /** For this long after an Escape a surge on the walk may go the way of the step into its fire tile. */
    const val ESCAPE_FACING_MS = 8_000L

    /** The first dive after an escape carries the step-in rule on for this long after it. */
    const val BACK_DIVE_FACING_MS = 3_000L

    /** The QUICK turn's click goes up to this many tiles straight back. */
    const val QUICK_BACK_MAX = 6

    /** The QUICK turn's Escape follows its click by a gaussian ~250 ms. */
    const val QUICK_DELAY_MEAN_MS = 250L
    const val QUICK_DELAY_MIN_MS = 150L
    const val QUICK_DELAY_MAX_MS = 450L
    const val QUICK_DELAY_SD_MS = 80

    /** A same-tick turn's walk on goes this far into the tick after the escape's. */
    const val WALK_ON_NEXT_TICK_MS = 30L

    /** The drawn facing counts as turned back when within this of the way back. */
    const val TURNED_FACING_TOLERANCE_DEG = 25.0

    /** A delayed turn not on its tile this long after the click is dropped and the walk goes on. */
    const val ESCAPE_TURN_GIVE_UP_MS = 1_800L

    /** A free escape standing still takes the nearest of the 8 ways within this of the drawn facing. */
    const val ESCAPE_FACING_TOLERANCE_DEG = 22.0

    /** After a landing the walk waits this long for its map before falling back. */
    const val LANDING_MAP_WAIT_MS = 2_000L

    /** Escape -> Dive goes when it gains within this of the best other move from here (it keeps Surge). */
    const val ESCAPE_FIRST_MARGIN = 1

    /** At a landing, an escape whose lock ends within this is waited for (the walk click held). */
    const val LANDING_LOCK_WAIT_MS = 1_500L

    /** The escape from a landing is kept this long past its lock's end before the walk goes on without it. */
    const val LANDING_ESCAPE_GRACE_MS = 400L

    /** A landing's facing is read no sooner than this after it, and once it has held this long. */
    const val LANDING_FACING_MIN_MS = 500L
    const val LANDING_FACING_STABLE_MS = 300L

    /** A landing's drawn facing logged no sooner than this after it. */
    const val ARRIVAL_FACING_LOG_MS = 600L

    /** How long after an escape-then-dive's landing the Surge by the last step stays held. */
    const val SURGE_BACK_HOLD_MS = 2_500L

    /** An escape -> dive pair held for the next tick at a landing keeps the landing's escape due at least this long. */
    const val LANDING_PAIR_HOLD_MS = 1_000L

    /** An escape's facing reverses the last hop's way for this long. */
    const val ESCAPE_REVERSED_MS = 2_500L

    /** A landing's drawn bearing counts as moved when it shifts more than this. */
    const val LANDING_BEARING_SLACK_DEG = 5

    /** The order the 8 ways are tried in: the first of equal plans wins. */
    val EIGHT_WAYS = listOf(
        Direction.WEST, Direction.SOUTH, Direction.EAST, Direction.NORTH,
        Direction.NORTH_WEST, Direction.SOUTH_WEST, Direction.SOUTH_EAST, Direction.NORTH_EAST,
    )

    /**
     * One escape the walker may cast: from each tile it may fire from ([fires]), the way it moves there and where it
     * lands; [gain] the least over them, [need] at that one. [click]: the walk click sent first to turn the player
     * round, null when the player already faces away from the way on.
     */
    data class EscapePlan(
        val click: Tile?,
        val fires: List<Tile>,
        val ways: List<Direction>,
        val landings: List<Tile>,
        val gain: Int,
        val need: Int,
        val note: String,
        val delayed: Boolean = false,
        val quick: Boolean = false,
    ) {
        val landing: Tile get() = landings[0]
        val way: Direction get() = ways[0]

        fun clears(): Boolean = gain >= need

        fun withNeed(n: Int): EscapePlan = if (n == need) this else copy(need = n)
    }

    /**
     * A turn under way: the walk click went, the escape goes once the server tile is on [click] (a delayed turn), or
     * [delayMs] after the click ([quick]). Shared by every walker: none clicks a walk meanwhile.
     */
    data class EscapeTurn(
        val click: Tile,
        val way: Direction,
        val landing: Tile,
        val gain: Int,
        val clickedAt: Long,
        val owner: String,
        val quick: Boolean,
        val delayMs: Long,
        val clickedFrom: Tile?,
        val facingAtClick: Int,
    )

    @Volatile
    var escapeTurn: EscapeTurn? = null

    /** [escapeTurn] was carried from a walk a re-plan stopped: the next walk checks it first. */
    @Volatile
    var escapeTurnCarried = false

    /** An escape -> dive pair held for the next tick's start: until then no walk click and no other hop. */
    @Volatile
    var escapePairWaitUntil = 0L

    /** Until then the escape from a landing is due: no other hop, no walk click, while its lock runs. */
    @Volatile
    var escapeLandingUntil = 0L

    /** The arrival whose landing facing was logged last. */
    @Volatile
    var arrivalFacingLogged = 0L

    /** The arrival the escape from a landing last logged its decision for. */
    @Volatile
    var escapeLandingLogged = 0L

    /** The drawn facing at a landing and since when it has held. */
    @Volatile
    var landingBearing = -1

    @Volatile
    var landingBearingSince = 0L

    /**
     * The least an escape needs while Surge is ready: what a surge would need ([HopRules.SURGE_MIN_GAIN], or
     * [SPARE_SURGE_MIN_GAIN] with both Surge charges up), a tick of steps less for a delayed turn.
     */
    fun surgeFirstNeed(surgeCharges: Int, delayed: Boolean): Int =
        spareNeed(HopRules.SURGE_MIN_GAIN, SurgeCharges.Hop.SURGE, surgeCharges) - if (delayed) ServerWalk.TICK_STEPS else 0

    /** [need] for a [hop] cast now: at most its spare-charge need while both its charges are up. */
    fun spareNeed(need: Int, hop: SurgeCharges.Hop, charges: Int): Int {
        val spare = if (hop == SurgeCharges.Hop.SURGE) SPARE_SURGE_MIN_GAIN else SPARE_ESCAPE_MIN_GAIN
        return if (charges == 2 && need > spare) spare else need
    }

    /** A Dive sent at [diveAt] leaves the player facing back: an Escape went [DIVE_AFTER_ESCAPE_BACK_MS] or less before. */
    fun diveFacesBack(diveAt: Long, escapeAt: Long): Boolean =
        escapeAt > 0 && diveAt >= escapeAt && diveAt - escapeAt <= DIVE_AFTER_ESCAPE_BACK_MS

    /** An Escape went [ESCAPE_FACING_MS] or less before [now]: the step into a fire tile may say the way. */
    fun afterEscapeFacing(now: Long, escapeAt: Long): Boolean = escapeAt > 0 && now >= escapeAt && now - escapeAt <= ESCAPE_FACING_MS

    /** A dive sent [DIVE_AFTER_ESCAPE_BACK_MS] or less after an escape went [BACK_DIVE_FACING_MS] or less before [now]. */
    fun afterBackDiveFacing(now: Long, diveAt: Long, escapeAt: Long): Boolean =
        diveFacesBack(diveAt, escapeAt) && now >= diveAt && now - diveAt <= BACK_DIVE_FACING_MS

    /** Within the step-in window of the last escape or the first dive after it. */
    fun afterEscapeFacing(now: Long): Boolean =
        afterEscapeFacing(now, HopCharges.escapeSentAt) || afterBackDiveFacing(now, HopCharges.backDiveAt, HopCharges.escapeSentAt)

    /**
     * When the Surge / Escape cooldown started by a hop sent at [sentAt], [inTick] ms into the server tick (-1: unknown),
     * lets the other go: the start of the tick it reaches the server in (the next one when sent late), plus
     * [SURGE_ESCAPE_GCD_TICKS].
     */
    fun sharedGcdEnd(sentAt: Long, inTick: Long): Long {
        val tick = TraversalSupport.TICK_MS
        if (inTick < 0) return sentAt + (SURGE_ESCAPE_GCD_TICKS + 1) * tick
        val start = sentAt - inTick + if (inTick >= LATE_IN_TICK_MS) tick else 0
        return start + SURGE_ESCAPE_GCD_TICKS * tick + GCD_MARGIN_MS
    }

    /** [server] is too far from the walk's first tile [start] to have landed there. */
    fun isTakeOff(server: Tile, start: Tile): Boolean = server.plane != start.plane || server.getLongestDelta(start) > TAKE_OFF_TILES

    /**
     * When the walk on may go after an escape sent at [sentAt], [inTick] ms into the tick (-1 unknown); 0 at once. An
     * escape sent [LATE_IN_TICK_MS] or later reaches the server in the next tick, and a walk click arriving in that tick
     * with it turns the player first, so the walk on waits for the tick after the escape's: a same-tick turn's always
     * (its click back is in the escape's tick), any escape's when it went late.
     */
    fun walkOnAt(sentAt: Long, inTick: Long, turn: Boolean): Long {
        val tick = TraversalSupport.TICK_MS
        if (inTick < 0) return if (turn) sentAt + tick else 0
        val escapeTickEnd = sentAt + (tick - inTick) + if (inTick >= LATE_IN_TICK_MS) tick else 0
        return if (turn || inTick >= LATE_IN_TICK_MS) escapeTickEnd + WALK_ON_NEXT_TICK_MS else 0
    }

    /** [bearing] (degrees, 0 N) within [tol] of [d]'s bearing. */
    fun facesWithin(bearing: Int, d: Direction?, tol: Double): Boolean {
        if (bearing < 0 || d == null) return false
        val off = abs(((bearing - HopModel.bearing(d)) % 360.0 + 540.0) % 360.0 - 180.0)
        return off <= tol
    }

    /** A server tick has started between [at] and [now] (unknown tick: a full tick has passed). */
    fun tickSince(at: Long, now: Long): Boolean {
        val into = TraversalSupport.msIntoTick()
        return if (into < 0) now - at >= TraversalSupport.TICK_MS else now - at > into
    }

    /** The first step of the server's walk from [from] to [to]; null when there is none. */
    fun firstStep(from: Tile?, to: Tile): Direction? {
        if (from == null || from == to) return null
        val p = LocalNav.serverPath(from, to)
        if (p == null || p.size < 2) return null
        return HopModel.direction(p[1].x - from.x, p[1].y - from.y)
    }

    /** Steps an escape landing on [landing] must gain: [ESCAPE_MIN_GAIN], or on the walk's last stretch by its end the end need. */
    fun escapeNeed(route: List<Tile>, at: Int, landing: Tile?): Int =
        if (HopRules.surgeNeed(route, at, landing) == HopRules.SURGE_END_MIN_GAIN) HopRules.SURGE_END_MIN_GAIN else ESCAPE_MIN_GAIN

    /** [fires] with the way the escape moves from each: the least gain toward [progress] and the need there; null when one does not move. */
    fun judgeEscape(
        route: List<Tile>,
        nearest: Int,
        progress: RouteProgress,
        fires: List<Tile>,
        ways: List<Direction>,
        click: Tile?,
        note: String,
    ): EscapePlan? {
        val landings = ArrayList<Tile>()
        var gain = Int.MAX_VALUE
        var need = ESCAPE_MIN_GAIN
        for (i in fires.indices) {
            val f = fires[i]
            val l = MovePrediction.escapeLanding(f, ways[i])
            if (l == f) return null
            landings += l
            val g = progress.gain(f, l)
            if (g < gain) {
                gain = g
                need = escapeNeed(route, nearest, l)
            }
        }
        return if (landings.isEmpty()) null else EscapePlan(click, fires.toList(), ways.toList(), landings, gain, need, note)
    }

    /**
     * An escape turned round by a walk click on the tile just behind [server] (the opposite of each of the 8 ways in
     * turn): the walk's next step out of every fire tile goes toward that tile, so the escape moves the other way. The
     * fire tiles are [onWalk], else the server tile. With [delay] the turn waits for the step back ([delayedEscape]). The
     * best by its least gain; null when none moves the player.
     */
    fun turnedEscape(
        route: List<Tile>,
        nearest: Int,
        server: Tile,
        progress: RouteProgress,
        onWalk: List<Tile>?,
        delay: Boolean = false,
    ): EscapePlan? {
        val from = if (!onWalk.isNullOrEmpty()) onWalk else listOf(server)
        var best: EscapePlan? = null
        for (way in EIGHT_WAYS) {
            val behind = Tile.of(server.x - way.delta.x, server.y - way.delta.y, server.plane)
            if (!LocalNav.walkable(behind)) continue
            if (delay) {
                val e = delayedEscape(route, nearest, server, progress, behind)
                if (e != null && (best == null || e.gain > best.gain)) best = e
                continue
            }
            val ways = ArrayList<Direction>()
            for (f in from) {
                val first = firstStep(f, behind) ?: break
                ways += HopModel.opposite(first) ?: break
            }
            if (ways.size != from.size) continue
            val e = judgeEscape(route, nearest, progress, from, ways, behind, "turned by a walk click on $behind")
            if (e != null && (best == null || e.gain > best.gain)) best = e
        }
        return best
    }

    /**
     * The delayed turn (Escape's last charge): a walk click on [behind] first; once the server shows the player on it, Escape
     * alone. The player then faces the step back and the escape goes the other way from [behind]. The tick spent
     * stepping back is taken off the gain and the need. Null when it does not move the player.
     */
    fun delayedEscape(route: List<Tile>, nearest: Int, server: Tile, progress: RouteProgress, behind: Tile): EscapePlan? {
        val back = firstStep(server, behind) ?: return null
        if (behind != Tile.of(server.x + back.delta.x, server.y + back.delta.y, server.plane)) return null
        val way = HopModel.opposite(back) ?: return null
        val l = MovePrediction.escapeLanding(behind, way)
        if (l == behind) return null
        val gain = progress.gain(server, l) - ServerWalk.TICK_STEPS
        val need = escapeNeed(route, nearest, l) - ServerWalk.TICK_STEPS
        return EscapePlan(
            behind, listOf(behind), listOf(way), listOf(l), gain, need,
            "a walk click on $behind, the escape once the player stands on it (last charge)", delayed = true,
        )
    }

    /**
     * The QUICK turn: a walk click on the furthest tile up to [QUICK_BACK_MAX] straight back that the server walks to in
     * a straight line, Escape ~250 ms later wherever the player is, and the walk on clicked straight after it. The least
     * gain over the fire tiles (the server tile or up to a tick back along that walk), counted from the server tile,
     * against the need less a tick. Null when there is no straight walk back or it does not move the player.
     */
    fun quickEscape(route: List<Tile>, nearest: Int, server: Tile, progress: RouteProgress, way: Direction): EscapePlan? {
        val back = HopModel.opposite(way) ?: return null
        var walk: List<Tile>? = null
        var click: Tile? = null
        for (k in QUICK_BACK_MAX downTo 1) {
            val t = Tile.of(server.x + back.delta.x * k, server.y + back.delta.y * k, server.plane)
            if (!LocalNav.walkable(t)) continue
            val p = LocalNav.serverPath(server, t)
            if (p != null && p.size == k + 1 && RouteWalker.straight(p, back)) {
                walk = p
                click = t
                break
            }
        }
        if (walk == null || click == null) return null
        val fires = ArrayList<Tile>()
        val ways = ArrayList<Direction>()
        val landings = ArrayList<Tile>()
        var gain = Int.MAX_VALUE
        var worst: Tile? = null
        for (i in 0..minOf(ServerWalk.TICK_STEPS, walk.size - 1)) {
            val f = walk[i]
            val l = MovePrediction.escapeLanding(f, way)
            if (l == f) return null
            fires += f
            ways += way
            landings += l
            val g = progress.gain(server, l)
            if (g < gain) {
                gain = g
                worst = l
            }
        }
        val need = escapeNeed(route, nearest, worst) - ServerWalk.TICK_STEPS
        return EscapePlan(
            click, fires, ways, landings, gain, need,
            "quick turn: a walk click on $click, Escape ~$QUICK_DELAY_MEAN_MS ms later, the walk on after it", quick = true,
        )
    }

    /** The best [quickEscape] over the 8 ways; null when none. */
    fun quickEscape(route: List<Tile>, nearest: Int, server: Tile, progress: RouteProgress): EscapePlan? {
        var best: EscapePlan? = null
        for (way in EIGHT_WAYS) {
            val e = quickEscape(route, nearest, server, progress, way)
            if (e != null && (best == null || e.gain > best.gain)) best = e
        }
        return best
    }

    /**
     * A turned escape waits for the step back unless both Escape charges are up: cast on the last charge a same-tick
     * turn went back the way the player ran 9 times in about 60. Unknown charges, or an escape sent within
     * [HopCharges.SPENT_MAX_MS]: delayed.
     */
    fun escapeTurnWaits(): Boolean {
        val sent = HopCharges.escapeSentAt
        if (sent > 0 && System.currentTimeMillis() - sent < HopCharges.SPENT_MAX_MS) return true
        return SurgeCharges.ready(SurgeCharges.Hop.ESCAPE) != 2
    }

    /** The shift between two bearings in degrees, 0..180. */
    fun bearingShift(a: Int, b: Int): Int = abs(((a - b) % 360 + 540) % 360 - 180)
}
