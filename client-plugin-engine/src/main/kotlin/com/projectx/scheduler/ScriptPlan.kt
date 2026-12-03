package com.projectx.scheduler

import com.google.gson.Gson
import com.google.gson.JsonObject as GsonObject
import com.google.gson.annotations.SerializedName
import com.projectx.script.api.MAX_BANK_PRESET
import kotlinx.serialization.json.JsonPrimitive

/**
 * One script in a plan, run for a random while between [minMinutes] and [maxMinutes], with [settings] (stored setting
 * keys to values) on top of the ones the player saved for it. With a [preset], that bank preset is loaded at the
 * nearest bank first; with a [dailyLimitMinutes], it runs no longer than that in a day.
 */
internal data class PlanStep(
    val script: String,
    val minMinutes: Int,
    val maxMinutes: Int,
    val settings: Map<String, JsonPrimitive> = emptyMap(),
    val preset: Int? = null,
    val dailyLimitMinutes: Int? = null,
)

/**
 * A script that breaks into the plan every [everyMinMinutes] to [everyMaxMinutes]: the script running then is paused,
 * this one runs, and the paused one carries on for the rest of its time. With [runFirst] it also runs at the start.
 */
internal data class TimedTask(
    val step: PlanStep,
    val everyMinMinutes: Int,
    val everyMaxMinutes: Int,
    val runFirst: Boolean = false,
)

/** Log out for [minMinutes] to [maxMinutes] after every [everyMinMinutes] to [everyMaxMinutes] of play. */
internal data class Breaks(val everyMinMinutes: Int, val everyMaxMinutes: Int, val minMinutes: Int, val maxMinutes: Int)

/** Play only from [startMinute] to [endMinute] of the day, local time; an end before the start runs past midnight. */
internal data class PlayHours(val startMinute: Int, val endMinute: Int) {
    fun contains(minuteOfDay: Int) =
        if (startMinute <= endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute
}

/**
 * What to do when a script fails: will not start, its preset cannot be loaded, or it stops by itself straight away.
 * [notify] tells the player through their notification settings. After [limit] failures in a row (0 for never) the
 * script is left out for the rest of the day, or with [stop] the whole plan ends and the account logs out.
 */
internal data class FailurePolicy(val notify: Boolean = true, val limit: Int = 3, val stop: Boolean = false)

/**
 * Scripts run one after another, each for its own random while, with a short random pause between them. A plan that
 * [repeat]s starts over after its last step; one that does not stops there. [timed] scripts break in on a schedule,
 * [breaks] log the account out now and then, and [playHours] keep it to part of the day. The launcher writes it.
 */
internal data class ScriptPlan(
    val name: String,
    val steps: List<PlanStep>,
    val repeat: Boolean = false,
    val pauseMinSeconds: Int = DEFAULT_PAUSE_MIN_SECONDS,
    val pauseMaxSeconds: Int = DEFAULT_PAUSE_MAX_SECONDS,
    val timed: List<TimedTask> = emptyList(),
    val breaks: Breaks? = null,
    val playHours: PlayHours? = null,
    val onFailure: FailurePolicy = FailurePolicy(),
) {
    // Gson fills fields without running a constructor, so anything left out reads as null here, never as a default.
    private class RawStep(
        val script: String?,
        @SerializedName("min_minutes") val minMinutes: Int?,
        @SerializedName("max_minutes") val maxMinutes: Int?,
        val settings: GsonObject?,
        val preset: Int?,
        @SerializedName("daily_limit_minutes") val dailyLimitMinutes: Int?,
        @SerializedName("every_min_minutes") val everyMinMinutes: Int?,
        @SerializedName("every_max_minutes") val everyMaxMinutes: Int?,
        @SerializedName("run_first") val runFirst: Boolean?,
    )

    private class RawBreaks(
        @SerializedName("every_min_minutes") val everyMinMinutes: Int?,
        @SerializedName("every_max_minutes") val everyMaxMinutes: Int?,
        @SerializedName("min_minutes") val minMinutes: Int?,
        @SerializedName("max_minutes") val maxMinutes: Int?,
    )

    private class RawHours(val start: String?, val end: String?)

    private class RawFailure(val notify: Boolean?, val limit: Int?, val stop: Boolean?)

    private class RawPlan(
        val name: String?,
        val steps: List<RawStep?>?,
        val repeat: Boolean?,
        @SerializedName("pause_min_seconds") val pauseMinSeconds: Int?,
        @SerializedName("pause_max_seconds") val pauseMaxSeconds: Int?,
        val timed: List<RawStep?>?,
        val breaks: RawBreaks?,
        @SerializedName("play_hours") val playHours: RawHours?,
        @SerializedName("on_failure") val onFailure: RawFailure?,
    )

    companion object {
        const val DEFAULT_PAUSE_MIN_SECONDS = 15
        const val DEFAULT_PAUSE_MAX_SECONDS = 90
        private const val MAX_MINUTES = 24 * 60
        private const val MAX_PAUSE_SECONDS = 10 * 60

        /** Booleans, numbers and text only: what a setting can hold. */
        private fun settingsOf(raw: GsonObject?): Map<String, JsonPrimitive> =
            raw?.entrySet()?.mapNotNull { (key, value) ->
                val p = value?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return@mapNotNull null
                key to when {
                    p.isBoolean -> JsonPrimitive(p.asBoolean)
                    p.isNumber -> JsonPrimitive(p.asLong)
                    else -> JsonPrimitive(p.asString)
                }
            }?.toMap().orEmpty()

        private fun stepOf(raw: RawStep): PlanStep? {
            val script = raw.script?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val min = raw.minMinutes ?: error("$script needs a shortest run")
            val max = raw.maxMinutes ?: min
            require(min in 1..MAX_MINUTES && max in min..MAX_MINUTES) {
                "$script must run between 1 minute and 24 hours, with the shortest no longer than the longest"
            }
            raw.preset?.let { require(it in 1..MAX_BANK_PRESET) { "$script's bank preset must be 1 to $MAX_BANK_PRESET" } }
            raw.dailyLimitMinutes?.let { require(it in 1..MAX_MINUTES) { "$script's daily limit must be 1 minute to 24 hours" } }
            return PlanStep(script, min, max, settingsOf(raw.settings), raw.preset, raw.dailyLimitMinutes)
        }

        private fun timedOf(raw: RawStep): TimedTask? {
            val step = stepOf(raw) ?: return null
            val min = raw.everyMinMinutes ?: error("${step.script} needs how often it runs")
            val max = raw.everyMaxMinutes ?: min
            require(min in 5..7 * MAX_MINUTES && max in min..7 * MAX_MINUTES) {
                "${step.script} must run every 5 minutes to 7 days, the shorter first"
            }
            return TimedTask(step, min, max, raw.runFirst ?: false)
        }

        private fun breaksOf(raw: RawBreaks?): Breaks? {
            raw ?: return null
            val everyMin = raw.everyMinMinutes ?: return null
            val everyMax = raw.everyMaxMinutes ?: everyMin
            val min = raw.minMinutes ?: error("breaks need a shortest length")
            val max = raw.maxMinutes ?: min
            require(everyMin in 10..MAX_MINUTES && everyMax in everyMin..MAX_MINUTES) {
                "breaks must come every 10 minutes to 24 hours of play, the shorter first"
            }
            require(min in 1..MAX_MINUTES && max in min..MAX_MINUTES) { "a break must last 1 minute to 24 hours, the shorter first" }
            return Breaks(everyMin, everyMax, min, max)
        }

        private fun minuteOf(text: String?, what: String): Int {
            val match = Regex("""(\d{1,2}):(\d{2})""").matchEntire(text?.trim().orEmpty())
                ?: error("play hours need a $what time like 09:00")
            val (hour, minute) = match.destructured
            require(hour.toInt() in 0..23 && minute.toInt() in 0..59) { "$text is not a time of day" }
            return hour.toInt() * 60 + minute.toInt()
        }

        private fun hoursOf(raw: RawHours?): PlayHours? {
            raw ?: return null
            if (raw.start.isNullOrBlank() && raw.end.isNullOrBlank()) return null
            val hours = PlayHours(minuteOf(raw.start, "start"), minuteOf(raw.end, "end"))
            require(hours.startMinute != hours.endMinute) { "play hours must start and end at different times" }
            return hours
        }

        /** The plan in [json], or why it cannot run. */
        fun parse(json: String): Result<ScriptPlan> = runCatching {
            val raw = Gson().fromJson(json, RawPlan::class.java) ?: error("empty plan")
            val steps = raw.steps.orEmpty().filterNotNull().mapNotNull(::stepOf)
            val timed = raw.timed.orEmpty().filterNotNull().mapNotNull(::timedOf)
            require(steps.isNotEmpty() || timed.isNotEmpty()) { "a plan needs at least one script" }
            val pauseMin = raw.pauseMinSeconds ?: DEFAULT_PAUSE_MIN_SECONDS
            val pauseMax = raw.pauseMaxSeconds ?: maxOf(pauseMin, DEFAULT_PAUSE_MAX_SECONDS)
            require(pauseMin in 0..MAX_PAUSE_SECONDS && pauseMax in pauseMin..MAX_PAUSE_SECONDS) {
                "the pause between scripts must be between 0 and 10 minutes"
            }
            val failure = raw.onFailure?.let { FailurePolicy(it.notify ?: true, (it.limit ?: 3).coerceIn(0, 100), it.stop ?: false) }
            ScriptPlan(
                name = raw.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Plan",
                steps = steps,
                repeat = raw.repeat ?: false,
                pauseMinSeconds = pauseMin,
                pauseMaxSeconds = pauseMax,
                timed = timed,
                breaks = breaksOf(raw.breaks),
                playHours = hoursOf(raw.playHours),
                onFailure = failure ?: FailurePolicy(),
            )
        }
    }
}
