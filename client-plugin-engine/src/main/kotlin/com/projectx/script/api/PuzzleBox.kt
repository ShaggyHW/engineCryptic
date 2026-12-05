package com.projectx.script.api

import com.projectx.game.input.Key
import com.projectx.game.interfaces.IFSlot
import com.projectx.puzzle.slide.InterfaceSlidePuzzleSource
import com.projectx.puzzle.slide.SlideMove
import com.projectx.puzzle.slide.SlidePuzzleSolver
import com.projectx.script.Script
import com.projectx.util.gaussian
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import world.gregs.voidps.gameval.Gameval

private val puzzleWindow by lazy { Gameval.requireId(Gameval.INTERFACE, "slide_puzzle") }
private val puzzleGrid by lazy { Gameval.requireComponentHash("slide_puzzle:puzzle_layer") }
private val puzzleClose by lazy { Gameval.requireComponentHash("slide_puzzle:trail_close") }
private val puzzleCheck by lazy { Gameval.requireComponentHash("slide_puzzle:check_button_layer") }
private val keyboardInverted by lazy { Gameval.requireId(Gameval.VARBIT, "slide_puzzle_keyboard_invert") }
private const val SIDE = 5
private const val FIRST_TILE_VARBIT = 39405
private const val BLANK_PIECE = 24
private val SOLVED = IntArray(SIDE * SIDE) { it }

private val puzzleBoard by lazy {
    InterfaceSlidePuzzleSource("puzzle-box", puzzleWindow, puzzleGrid and 0xFFFF, SIDE, SIDE, FIRST_TILE_VARBIT, BLANK_PIECE)
}

/** Whether a sliding-tile puzzle box (a treasure-trail puzzle) is open. */
val puzzleBoxOpen: Boolean get() = interfaces.isOpen(puzzleWindow)

/** [solvePuzzleBox] with nothing to stop it. Kept as its own function: scripts built against it link to this one. */
@JvmSynthetic
suspend fun Script.solvePuzzleBox(): Boolean = solvePuzzleBox { false }

/** The open puzzle box's board reads solved. False when no box is open or the board can't be read. */
val puzzleBoxSolved: Boolean get() = puzzleBoxOpen && puzzleBoard.readBoard()?.isSolved(SOLVED) == true

/** One click on the open puzzle box's close button, not waited for. False when no box is open or the click failed. */
fun clickPuzzleBoxClose(): Boolean = puzzleBoxOpen && IFSlot(puzzleClose ushr 16, puzzleClose and 0xFFFF).click(1)

/** Closes the open puzzle box: its close button, then Escape if that didn't shut it. True once no box is open. */
@JvmSynthetic
suspend fun Script.closePuzzleBox(): Boolean {
    if (!puzzleBoxOpen) return true
    clickPuzzleBoxClose()
    delayUntil(gaussian(1500L, 90_000L)) { !puzzleBoxOpen }
    if (puzzleBoxOpen) pressKey(Key.ESCAPE)
    delayUntil(gaussian(2400L, 360_000L)) { !puzzleBoxOpen }
    return !puzzleBoxOpen
}

/**
 * Solves the open sliding-tile puzzle box one slide at a time with the arrow keys, waiting for each slide to land
 * before the next and planning again whenever the board isn't what it expected. Presses Check and closes the box once
 * solved. Returns true when the picture is complete, false when no box is open, it couldn't be solved, or [stopWhen]
 * came true. [stopWhen] is asked before every slide and leaves the box open where it stood, so a caller can deal with
 * whatever stopped it (an attacker, a time limit) and solve on later without cancelling a keystroke halfway.
 * Java: `Wait.solvePuzzleBox`.
 */
@JvmSynthetic
suspend fun Script.solvePuzzleBox(stopWhen: () -> Boolean): Boolean {
    var slideTiles = varps.getVarBit(keyboardInverted) == 0
    repeat(MAX_REPLANS) {
        if (!puzzleBoxOpen || stopWhen()) return false
        val board = puzzleBoard.readBoard() ?: return false
        if (board.isSolved(SOLVED)) return checkAndClose()
        // The search can take its whole budget: off the game thread, or the client freezes while it plans.
        val moves = withContext(Dispatchers.Default) { SlidePuzzleSolver.solve(board, SOLVED, budgetMs = 3000L) } ?: return false
        var expected = board
        for (move in moves) {
            if (stopWhen()) return false
            // The tiles move in a client script that a synthetic click doesn't run; the arrow keys slide them instead.
            pressKey(arrowFor(move, slideTiles) ?: return@repeat)
            expected = expected.applied(move)
            delayUntil(gaussian(1800L, 250_000L)) { puzzleBoard.readBoard()?.tiles?.contentEquals(expected.tiles) == true }
            val now = puzzleBoard.readBoard()
            if (now?.tiles?.contentEquals(expected.tiles) != true) {
                if (now?.blankSlot() == 2 * move.blankSlot - move.tileSlot) slideTiles = !slideTiles
                return@repeat
            }
            delay(170, 2500)
        }
    }
    return puzzleBoxSolved && checkAndClose()
}

private suspend fun Script.checkAndClose(): Boolean {
    delay(420, 22_500)
    IFSlot(puzzleCheck ushr 16, puzzleCheck and 0xFFFF).click(1)
    delay(900, 90_000)
    closePuzzleBox()
    return true
}

private const val MAX_REPLANS = 6

// An arrow key slides a tile that way, so the gap goes the other way; the puzzle's invert option swaps the two.
private fun arrowFor(move: SlideMove, slideTiles: Boolean): Key? =
    when (if (slideTiles) move.blankSlot - move.tileSlot else move.tileSlot - move.blankSlot) {
        -SIDE -> Key.UP
        SIDE -> Key.DOWN
        -1 -> Key.LEFT
        1 -> Key.RIGHT
        else -> null
    }
