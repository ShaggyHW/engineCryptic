package com.projectx.script.api

import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.type.data.AchievementProgressRequirement
import world.gregs.voidps.cache.type.data.AchievementType
import world.gregs.voidps.cache.type.data.AchievementVarValue

enum class AchievementStatus {
    COMPLETE,
    INCOMPLETE,

    /** Waits on something its cache definition cannot answer, such as a var compared to one exact value. */
    UNKNOWN,
}

/** A counter an achievement waits on: [current] of [target], such as flax picked out of 5. */
class AchievementProgress internal constructor(
    val text: String,
    val current: Int,
    val target: Int,
) {
    val isMet: Boolean get() = current >= target

    override fun toString() = "$text $current/$target"
}

/** A var an achievement compares to one [value], rather than counting up; [current] is the var's live value. */
class AchievementValueCheck internal constructor(
    val text: String,
    val current: Int,
    val value: Int,
) {
    override fun toString() = "$text $current (wants $value)"
}

/** An achievement from the game cache, with the player's progress read live from the vars it names. */
class Achievement internal constructor(private val type: AchievementType) {
    val id: Int get() = type.id
    val name: String get() = type.name
    val description: String get() = type.description
    val points: Int get() = type.points ?: 0

    val status: AchievementStatus get() = Achievements.status(id)

    val isComplete: Boolean get() = status == AchievementStatus.COMPLETE

    /** The tasks a set achievement, such as "Seers' Village Set Tasks - Easy", is completed by. */
    val subAchievements: List<Achievement> get() = type.subAchievements.mapNotNull(Achievements::get)

    val progress: List<AchievementProgress>
        get() = type.varpRequirements.orEmpty().map { it.progress(varps::getVar) } +
            type.varpSubRequirements.orEmpty().map { it.progress(varps::getVar) } +
            type.varbitRequirements.orEmpty().map { it.progress(varps::getVarBit) } +
            type.varbitSubRequirements.orEmpty().map { it.progress(varps::getVarBit) }

    /** The checks that leave [status] UNKNOWN: the engine cannot tell how the game combines them. */
    val valueChecks: List<AchievementValueCheck>
        get() = type.varpValueRequirements.orEmpty().map { it.check(varps::getVar) } +
            type.varpValueSubRequirements.orEmpty().map { it.check(varps::getVar) } +
            type.varbitValueRequirements.orEmpty().map { it.check(varps::getVarBit) } +
            type.varbitValueSubRequirements.orEmpty().map { it.check(varps::getVarBit) }

    override fun toString() = name
}

private fun AchievementProgressRequirement.progress(read: (Int) -> Int) =
    AchievementProgress(text, (target - remaining(read)).coerceAtLeast(0), target)

private fun AchievementVarValue.check(read: (Int) -> Int) = AchievementValueCheck(text, read(varId), value)

/** Achievements as the game cache defines them, checked against the player's live vars, levels and quests. */
object Achievements {
    @JvmStatic
    fun get(id: Int): Achievement? = Cache.achievement(id)?.takeIf { it.id == id }?.let(::Achievement)

    /** By the name the achievements window shows, ignoring case. */
    @JvmStatic
    fun get(name: String): Achievement? = Cache.achievements.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let(::Achievement)

    @JvmStatic
    fun status(id: Int): AchievementStatus = when (AchievementCheck.met(id)) {
        true -> AchievementStatus.COMPLETE
        false -> AchievementStatus.INCOMPLETE
        null -> AchievementStatus.UNKNOWN
    }

    @JvmStatic
    fun isComplete(id: Int): Boolean = status(id) == AchievementStatus.COMPLETE

    @JvmStatic
    fun isComplete(name: String): Boolean = get(name)?.isComplete == true
}
