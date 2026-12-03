package com.projectx.scheduler

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.input.Key
import com.projectx.game.input.action.ActionInput
import com.projectx.game.nxt.MainState
import com.projectx.game.nxt.interfaces.ScreenRect
import com.projectx.script.Script
import com.projectx.script.api.bankOpen
import com.projectx.script.api.clickKey
import com.projectx.script.api.equipment
import com.projectx.script.api.interfaces
import com.projectx.script.api.inventory
import com.projectx.script.api.loadBankPresetPaged
import com.projectx.script.api.openNearestBank
import com.projectx.util.gaussian
import world.gregs.voidps.gameval.Gameval
import java.util.concurrent.ThreadLocalRandom

/** How an engine job a plan ran ended: [failure] is null when it did what it was for. */
internal data class TaskOutcome(val failure: String?)

/**
 * A job the plan runs itself between scripts. It is ticked by [ScriptPlans] rather than started through the
 * executor, so the store's start checks, which are for the player's own scripts, never hold it up.
 */
internal abstract class PlanTask : Script() {
    @Volatile
    var outcome: TaskOutcome? = null
        private set

    /** Null once done, otherwise why it could not be. */
    protected abstract suspend fun perform(): String?

    final override suspend fun loop() {
        // A task failing must end the task, not the plan or the client, so its throw becomes its failure.
        val failure = try {
            perform()
        } catch (e: Exception) {
            "${e::class.java.simpleName}: ${e.message}"
        }
        outcome = TaskOutcome(failure)
        stop()
    }

    override fun onStart() = Unit
    override fun onStop() = Unit

    protected val mainState: Int get() = Bootstrap.client.mainState

    protected fun rectOf(component: String): ScreenRect? {
        val hash = Gameval.requireComponentHash(component)
        val live = interfaces.getComponentRaw(hash ushr 16, hash and 0xFFFF) ?: return null
        return live.screenRect?.takeIf { live.visible && it.width > 0 && it.height > 0 }
    }

    protected fun onScreen(component: String) = rectOf(component) != null

    /**
     * Clicks [component] with the mouse, the way a player would, so the game runs the button's own script: a fired
     * component action skips it, and the logout and lobby buttons do all their work there.
     */
    protected suspend fun press(component: String): Boolean {
        val rect = rectOf(component) ?: return false
        val random = ThreadLocalRandom.current()
        val x = rect.x + rect.width / 4 + random.nextInt(maxOf(1, rect.width / 2))
        val y = rect.y + rect.height / 4 + random.nextInt(maxOf(1, rect.height / 2))
        ActionInput.moveMouse(x, y)
        delay(90, 40)
        ActionInput.leftClickDown(x, y)
        delay(70, 25)
        ActionInput.leftClickUp(x, y)
        return true
    }
}

/** Leaves the game for the lobby through the Escape menu's Exit to Lobby. */
internal class LogOutTask : PlanTask() {
    override suspend fun perform(): String? {
        repeat(ATTEMPTS) {
            if (mainState == MainState.LOBBY_SCREEN) return null
            if (mainState == MainState.LOGGED_IN) {
                if (!onScreen(EXIT_TO_LOBBY)) {
                    clickKey(Key.ESCAPE)
                    delayUntil(gaussian(2500L, 400L)) { onScreen(EXIT_TO_LOBBY) }
                }
                if (press(EXIT_TO_LOBBY)) {
                    delayUntil(gaussian(4000L, 600L)) { mainState != MainState.LOGGED_IN || onScreen(CONFIRM) }
                    if (onScreen(CONFIRM)) press(CONFIRM)
                }
            }
            delayUntil(gaussian(25_000L, 3_000L)) { mainState == MainState.LOBBY_SCREEN }
        }
        return if (mainState == MainState.LOBBY_SCREEN) null else "the game would not go back to the lobby"
    }

    private companion object {
        const val ATTEMPTS = 3
        const val EXIT_TO_LOBBY = "escape_menu:logout_lobby_button"
        const val CONFIRM = "escape_menu:esc_logout_yes_click"
    }
}

/** Enters the game from the lobby with its Play button. */
internal class LogInTask : PlanTask() {
    override suspend fun perform(): String? {
        repeat(ATTEMPTS) {
            if (mainState == MainState.LOGGED_IN) return null
            delayUntil(gaussian(15_000L, 2_000L)) { onScreen(PLAY) || mainState == MainState.LOGGED_IN }
            if (press(PLAY)) delayUntil(gaussian(90_000L, 5_000L)) { mainState == MainState.LOGGED_IN }
        }
        return if (mainState == MainState.LOGGED_IN) null else "the lobby's Play button did not get into the game"
    }

    private companion object {
        const val ATTEMPTS = 3
        const val PLAY = "lobbyscreen:login_button"
    }
}

/** Walks to the nearest bank and loads bank preset [preset], for the script that comes next. */
internal class PresetTask(private val preset: Int) : PlanTask() {
    override suspend fun perform(): String? {
        repeat(ATTEMPTS) {
            if (!openNearestBank()) return@repeat
            val before = carried()
            if (loadBankPresetPaged(preset)) {
                delayUntil(gaussian(4500L, 600L)) { !bankOpen || carried() != before }
                return null
            }
            delay(600, 200)
        }
        return if (bankOpen) "bank preset $preset could not be loaded" else "no bank could be reached to load preset $preset"
    }

    private fun carried() = inventory.map { it.id to it.amount } + equipment.map { it.id }

    private companion object {
        const val ATTEMPTS = 2
    }
}
