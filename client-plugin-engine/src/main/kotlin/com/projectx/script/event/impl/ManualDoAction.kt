package com.projectx.script.event.impl

import com.projectx.game.nxt.DoActionOpcode
import com.projectx.script.event.Event

/** A menu entry the player clicked by hand. */
class ManualDoAction(val opcode: DoActionOpcode, val target: Any) : Event {

    /** The menu option as the game shows it ("Rub", "Climb-up", "Continue"), or "" when the client gave none. */
    var option: String = ""
        private set

    /** The interface op the client sent with a component or dialogue click, or -1 for every other click. */
    var op: Int = -1
        private set

    constructor(opcode: DoActionOpcode, target: Any, option: String, op: Int) : this(opcode, target) {
        this.option = option
        this.op = op
    }
}
