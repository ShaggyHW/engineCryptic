package com.projectx.scheduler

import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** An engine job the plan runs between scripts. */
internal sealed interface TaskKind {
    data class Preset(val number: Int) : TaskKind
    data object LogOut : TaskKind
    data object LogIn : TaskKind
}

/** What a plan needs of the client. */
internal interface PlanHost {
    fun loggedIn(): Boolean

    fun inLobby(): Boolean

    /**
     * Starts [script] with [settings] on top of its saved ones; returns the name it runs under, or null when there is no
     * such script or it was refused.
     */
    fun start(script: String, settings: Map<String, JsonPrimitive>): String?

    fun isRunning(name: String): Boolean

    /** False while the script says stopping now would leave the account in trouble, such as mid-fight. */
    fun safeToStop(name: String): Boolean

    fun stop(name: String)

    /** Starts [task] in place of any other; its result is read with [taskOutcome]. */
    fun startTask(task: TaskKind)

    /** How the last task ended, or null while it runs. */
    fun taskOutcome(): TaskOutcome?

    fun cancelTask()

    /** How long [script] has run today, across every plan and restart. */
    fun usedToday(script: String): Long

    fun addUsage(script: String, millis: Long)

    fun notify(title: String, message: String)

    fun now(): Long

    fun zone(): ZoneId

    /** A number in [0, 1). */
    fun random(): Double
}

/**
 * Works through a [ScriptPlan], one call to [tick] at a time. It runs the rotation's scripts in turn, each for its random
 * while (time spent logged out does not count), with its bank preset loaded first. A timed script that comes due pauses
 * the rotation's script once it is safe to stop, runs, and hands back to the paused one for the rest of its time. Breaks
 * and play hours log the account out and back in; daily limits and repeated failures leave a script out.
 */
internal class PlanRunner(val plan: ScriptPlan, private val host: PlanHost) {
    private sealed interface Job {
        val step: PlanStep
    }

    private data class Rotation(val index: Int, override val step: PlanStep) : Job

    private data class Timed(val index: Int, override val step: PlanStep) : Job

    private enum class RestStage { LOGGING_OUT, AWAY, LOGGING_IN }

    private enum class RestReason(val label: String) {
        BREAK("On a break"),
        HOURS("Outside play hours"),
        LIMITS("Daily limits reached"),
        WAITING("Nothing due"),
        STOPPING("Stopped"),
    }

    private sealed interface Phase {
        data object Choosing : Phase
        data class Queued(val job: Job, val resumeMs: Long?) : Phase
        data class Preparing(val job: Job, val resumeMs: Long?) : Phase
        data class Running(val job: Job, val name: String, val startedAt: Long, val endsAt: Long, val stopWantedSince: Long? = null) : Phase
        data class Stopping(val job: Job, val name: String, val since: Long) : Phase
        data class Pausing(val until: Long) : Phase
        data class Resting(val until: Long?, val reason: RestReason, val stage: RestStage) : Phase
        data object Finished : Phase
    }

    private var phase: Phase = Phase.Choosing
    private var started = false
    private var lastTick: Long? = null
    private var nextRotation = 0
    private var resume: Pair<Int, Long>? = null
    private val timedDue = LongArray(plan.timed.size)
    private var playMs = 0L
    private var nextBreakAt = Long.MAX_VALUE
    private val failures = HashMap<String, Int>()
    private val leftOutToday = HashSet<String>()
    private var day: LocalDate? = null
    private var lobbySince: Long? = null
    private var loggingIn = false

    /** The last thing worth telling the user that went wrong, such as a script that would not start. */
    var problem: String? = null
        private set

    val finished: Boolean get() = phase == Phase.Finished

    /** The script the plan is running now, or null. */
    val current: String?
        get() = when (val p = phase) {
            is Phase.Running -> p.name
            is Phase.Stopping -> p.name
            else -> null
        }

    fun tick() {
        val now = host.now()
        val delta = lastTick?.let { (now - it).coerceIn(0, MAX_TICK_GAP_MS) } ?: 0L
        lastTick = now
        if (!started) begin(now)
        newDay(now)
        if (host.loggedIn() && phase !is Phase.Resting) playMs += delta
        when (val p = phase) {
            Phase.Choosing -> choose(now)
            is Phase.Queued -> if (host.loggedIn()) prepare(p, now) else keepLoggedIn(now)
            is Phase.Preparing -> preparing(p, now)
            is Phase.Running -> running(p, now, delta)
            is Phase.Stopping -> if (!host.isRunning(p.name) || now - p.since > STOP_GRACE_MS) ran(p.job, now)
            is Phase.Pausing -> if (now >= p.until) choose(now)
            is Phase.Resting -> resting(p, now)
            Phase.Finished -> Unit
        }
    }

    private fun begin(now: Long) {
        started = true
        plan.timed.forEachIndexed { i, task -> timedDue[i] = if (task.runFirst) now else now + interval(task) }
        plan.breaks?.let { nextBreakAt = minutes(it.everyMinMinutes, it.everyMaxMinutes) }
    }

    private fun newDay(now: Long) {
        val today = at(now).toLocalDate()
        if (day != today) leftOutToday.clear()
        day = today
    }

    private fun choose(now: Long) {
        val hours = plan.playHours
        if (hours != null && !hours.contains(minuteOfDay(now))) return rest(nextStart(hours, now), RestReason.HOURS, now)
        plan.breaks?.let { breaks ->
            if (playMs >= nextBreakAt) {
                nextBreakAt = playMs + minutes(breaks.everyMinMinutes, breaks.everyMaxMinutes)
                return rest(now + minutes(breaks.minMinutes, breaks.maxMinutes), RestReason.BREAK, now)
            }
        }
        dueTimed(now)?.let { return queue(it, null, now) }
        resume?.let { (index, remaining) ->
            resume = null
            val step = plan.steps[index]
            if (runnable(step)) return queue(Rotation(index, step), remaining, now)
        }
        nextRotationJob()?.let { return queue(it, null, now) }
        if (plan.steps.isNotEmpty() && !plan.repeat && nextRotation >= plan.steps.size) {
            phase = Phase.Finished
            return
        }
        val nextTimed = timedDue.indices.filter { runnable(plan.timed[it].step) }.minOfOrNull { timedDue[it] }
        if (plan.steps.isEmpty() && nextTimed != null) {
            return if (nextTimed - now > IDLE_LOGOUT_MS) rest(nextTimed, RestReason.WAITING, now) else { phase = Phase.Pausing(nextTimed); Unit }
        }
        rest(minOf(nextMidnight(now), nextTimed ?: Long.MAX_VALUE), RestReason.LIMITS, now)
    }

    private fun dueTimed(now: Long): Timed? {
        plan.timed.forEachIndexed { i, task ->
            if (timedDue[i] > now) return@forEachIndexed
            if (runnable(task.step)) return Timed(i, task.step)
            timedDue[i] = if (task.step.script in leftOutToday) nextMidnight(now) else now + interval(task)
        }
        return null
    }

    private fun nextRotationJob(): Rotation? {
        val size = plan.steps.size
        repeat(size) {
            if (nextRotation >= size) {
                if (!plan.repeat) return null
                nextRotation = 0
            }
            val index = nextRotation
            val step = plan.steps[index]
            if (runnable(step)) return Rotation(index, step)
            nextRotation++
        }
        return null
    }

    private fun runnable(step: PlanStep) = step.script !in leftOutToday && allowance(step) >= MIN_RUN_MS

    private fun allowance(step: PlanStep): Long =
        step.dailyLimitMinutes?.let { it * MINUTE_MS - host.usedToday(step.script) } ?: Long.MAX_VALUE

    private fun queue(job: Job, resumeMs: Long?, now: Long) {
        val queued = Phase.Queued(job, resumeMs)
        phase = queued
        if (host.loggedIn()) prepare(queued, now)
    }

    private fun prepare(p: Phase.Queued, now: Long) {
        lobbySince = null
        val preset = p.job.step.preset ?: return launch(p.job, p.resumeMs, now)
        host.startTask(TaskKind.Preset(preset))
        phase = Phase.Preparing(p.job, p.resumeMs)
    }

    private fun preparing(p: Phase.Preparing, now: Long) {
        val outcome = host.taskOutcome() ?: return
        val failure = outcome.failure ?: return launch(p.job, p.resumeMs, now)
        fail(p.job, "${p.job.step.script}: $failure", now)
    }

    private fun launch(job: Job, resumeMs: Long?, now: Long) {
        val step = job.step
        when (job) {
            is Rotation -> nextRotation = job.index + 1
            is Timed -> timedDue[job.index] = now + interval(plan.timed[job.index])
        }
        val name = host.start(step.script, step.settings)
            ?: return fail(job, "${step.script} would not start: check its name and that you own it", now)
        val length = minOf(resumeMs ?: minutes(step.minMinutes, step.maxMinutes), allowance(step))
        phase = Phase.Running(job, name, now, now + length)
    }

    private fun running(p: Phase.Running, now: Long, delta: Long) {
        if (!host.loggedIn()) {
            phase = p.copy(endsAt = p.endsAt + delta)
            keepLoggedIn(now)
            return
        }
        lobbySince = null
        host.addUsage(p.job.step.script, delta)
        if (!host.isRunning(p.name)) {
            val ran = now - p.startedAt
            return if (ran < EARLY_STOP_MS) fail(p.job, "${p.name} stopped by itself after ${ran / 1000}s", now) else ran(p.job, now)
        }
        if (now < p.endsAt && !mustYield(p.job, now)) return
        val since = p.stopWantedSince ?: now
        if (p.stopWantedSince == null) phase = p.copy(stopWantedSince = now)
        if (!host.safeToStop(p.name) && now - since < STOP_WAIT_MAX_MS) return
        if (p.job is Rotation && now < p.endsAt) resume = p.job.index to (p.endsAt - now)
        host.stop(p.name)
        phase = Phase.Stopping(p.job, p.name, now)
    }

    /** Whether a script must make way early: play hours are over, or, for the rotation, a break or timed script is due. */
    private fun mustYield(job: Job, now: Long): Boolean {
        val hours = plan.playHours
        if (hours != null && !hours.contains(minuteOfDay(now))) return true
        if (job !is Rotation) return false
        if (plan.breaks != null && playMs >= nextBreakAt) return true
        return plan.timed.indices.any { timedDue[it] <= now && runnable(plan.timed[it].step) }
    }

    private fun ran(job: Job, now: Long) {
        failures.remove(job.step.script)
        pause(now)
    }

    private fun fail(job: Job, message: String, now: Long) {
        val script = job.step.script
        val count = (failures[script] ?: 0) + 1
        failures[script] = count
        problem = message
        // A failure still uses the turn, so a script that keeps failing is not retried the moment the pause ends.
        when (job) {
            is Rotation -> nextRotation = job.index + 1
            is Timed -> timedDue[job.index] = now + interval(plan.timed[job.index])
        }
        if (plan.onFailure.notify) host.notify("${plan.name}: $script", message)
        val limit = plan.onFailure.limit
        if (limit > 0 && count >= limit) {
            if (plan.onFailure.stop) {
                problem = "$message. Plan stopped after $count failures in a row"
                resume = null
                return rest(null, RestReason.STOPPING, now)
            }
            leftOutToday += script
            problem = "$message. Left out for the rest of today"
        }
        pause(now)
    }

    private fun pause(now: Long) {
        val seconds = between(plan.pauseMinSeconds, plan.pauseMaxSeconds)
        phase = Phase.Pausing(now + seconds * 1000L)
    }

    /** Logs out until [until]; null logs out for good, ending the plan. */
    private fun rest(until: Long?, reason: RestReason, now: Long) {
        val stage = if (host.loggedIn()) {
            host.startTask(TaskKind.LogOut)
            RestStage.LOGGING_OUT
        } else RestStage.AWAY
        phase = Phase.Resting(until, reason, stage)
        if (stage == RestStage.AWAY) resting(phase as Phase.Resting, now)
    }

    private fun resting(p: Phase.Resting, now: Long) {
        when (p.stage) {
            RestStage.LOGGING_OUT -> host.taskOutcome()?.let { outcome ->
                outcome.failure?.let { problem = "Could not log out: $it" }
                phase = p.copy(stage = RestStage.AWAY)
            }
            RestStage.AWAY -> {
                val until = p.until ?: run {
                    phase = Phase.Finished
                    return
                }
                if (now < until) return
                val hours = plan.playHours
                if (hours != null && !hours.contains(minuteOfDay(now))) {
                    phase = p.copy(until = nextStart(hours, now), reason = RestReason.HOURS)
                    return
                }
                if (host.loggedIn()) {
                    phase = Phase.Choosing
                    return
                }
                host.startTask(TaskKind.LogIn)
                phase = p.copy(stage = RestStage.LOGGING_IN)
            }
            RestStage.LOGGING_IN -> host.taskOutcome()?.let { outcome ->
                val failure = outcome.failure
                if (failure == null) {
                    phase = Phase.Choosing
                } else {
                    problem = "Could not log back in: $failure"
                    phase = p.copy(stage = RestStage.AWAY, until = now + LOGIN_RETRY_MS)
                }
            }
        }
    }

    /** Gets back into the game when the plan wants to play and the client sits in the lobby, after a disconnect say. */
    private fun keepLoggedIn(now: Long) {
        if (loggingIn) {
            val outcome = host.taskOutcome() ?: return
            loggingIn = false
            outcome.failure?.let { problem = "Could not log back in: $it" }
            lobbySince = now
            return
        }
        if (!host.inLobby()) {
            lobbySince = null
            return
        }
        val since = lobbySince ?: now.also { lobbySince = it }
        if (now - since < LOBBY_GRACE_MS) return
        host.startTask(TaskKind.LogIn)
        loggingIn = true
    }

    /** Stops the script the plan is running, if any, and ends the plan. */
    fun cancel() {
        current?.let { if (host.isRunning(it)) host.stop(it) }
        if (phase is Phase.Preparing || phase is Phase.Resting || loggingIn) host.cancelTask()
        phase = Phase.Finished
    }

    /** One line for the launcher: where the plan is and what comes next. */
    fun describe(): String {
        val now = host.now()
        val here = when (val p = phase) {
            Phase.Choosing -> "Choosing what to run next"
            is Phase.Queued -> "Waiting to be in game to start ${p.job.step.script}"
            is Phase.Preparing -> "Loading bank preset ${p.job.step.preset} for ${p.job.step.script}"
            is Phase.Running -> {
                val where = when (val job = p.job) {
                    is Rotation -> " (${job.index + 1}/${plan.steps.size})"
                    is Timed -> " (timed)"
                }
                val left = if (p.stopWantedSince != null) "waiting for a safe moment to stop" else "${remaining(p.endsAt - now)} left"
                "${p.name}$where, $left"
            }
            is Phase.Stopping -> "Stopping ${p.name}"
            is Phase.Pausing -> "Pausing, ${remaining(p.until - now)}"
            is Phase.Resting -> when (p.stage) {
                RestStage.LOGGING_OUT -> "Logging out: ${p.reason.label.lowercase()}"
                RestStage.LOGGING_IN -> "Logging back in"
                RestStage.AWAY -> p.until?.let { "${p.reason.label} until ${clock(it)}" } ?: p.reason.label
            }
            Phase.Finished -> return "Finished"
        }
        val upcoming = buildList {
            timedDue.indices.minByOrNull { timedDue[it] }?.let { i ->
                if (timedDue[i] > now) add("${plan.timed[i].step.script} in ${remaining(timedDue[i] - now)}")
            }
            if (plan.breaks != null && nextBreakAt != Long.MAX_VALUE && phase !is Phase.Resting) {
                add("break in ${remaining((nextBreakAt - playMs).coerceAtLeast(0))}")
            }
        }
        return if (upcoming.isEmpty()) here else here + " · " + upcoming.joinToString(" · ")
    }

    private fun at(millis: Long): ZonedDateTime = Instant.ofEpochMilli(millis).atZone(host.zone())

    private fun minuteOfDay(now: Long) = at(now).let { it.hour * 60 + it.minute }

    private fun nextStart(hours: PlayHours, now: Long): Long {
        val zoned = at(now)
        var start = zoned.toLocalDate().atTime(hours.startMinute / 60, hours.startMinute % 60).atZone(host.zone())
        if (!start.isAfter(zoned)) start = start.plusDays(1)
        return start.toInstant().toEpochMilli() + between(0, START_JITTER_MINUTES) * MINUTE_MS
    }

    private fun nextMidnight(now: Long): Long =
        at(now).toLocalDate().plusDays(1).atStartOfDay(host.zone()).toInstant().toEpochMilli() +
            between(5, START_JITTER_MINUTES + 5) * MINUTE_MS

    private fun clock(millis: Long): String = at(millis).format(CLOCK)

    private fun interval(task: TimedTask) = minutes(task.everyMinMinutes, task.everyMaxMinutes)

    private fun minutes(min: Int, max: Int) = between(min, max) * MINUTE_MS

    private fun between(min: Int, max: Int): Int {
        val span = (max - min).coerceAtLeast(0)
        return min + (host.random() * (span + 1)).toInt().coerceAtMost(span)
    }

    private fun remaining(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0) + 999) / 1000
        val minutes = (seconds + 59) / 60
        return when {
            seconds < 60 -> "${seconds}s"
            minutes < 60 -> "$minutes min"
            else -> "${minutes / 60}h ${minutes % 60}m"
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val STOP_GRACE_MS = 30_000L
        const val STOP_WAIT_MAX_MS = 10 * MINUTE_MS
        const val EARLY_STOP_MS = 2 * MINUTE_MS
        const val MIN_RUN_MS = MINUTE_MS
        const val LOBBY_GRACE_MS = 30_000L
        const val LOGIN_RETRY_MS = 5 * MINUTE_MS
        const val IDLE_LOGOUT_MS = 10 * MINUTE_MS
        const val MAX_TICK_GAP_MS = 10_000L
        const val START_JITTER_MINUTES = 10
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
