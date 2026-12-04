package com.projectx.game.nxt.entity

import com.projectx.game.bootstrap.Bootstrap
import com.projectx.game.memory.NativeAccess.readInt
import com.projectx.game.nxt.OProjectile
import com.projectx.game.nxt.entity.npc.NPC
import com.projectx.game.nxt.entity.player.Player
import world.gregs.voidps.type.Tile
import java.lang.foreign.MemorySegment

private const val TARGET_NPC = 1
private const val TARGET_PLAYER = 2

class Projectile(raw: MemorySegment) : Entity(raw) {
    override val size
        get() = 0

    val id
        get() = ptr.readInt(OProjectile.ID)

    private val lockOnTarget
        get() = ptr.readInt(OProjectile.LOCKON_SERVER_INDEX)

    /** The client cycle it starts flying; compare with `clientCycle`. Windows clients only for now. */
    val startCycle: Int
        get() = absolute(ptr.readInt(OProjectile.START_CYCLE))

    /** The client cycle it lands and disappears; `endCycle - clientCycle` is how many 20 ms frames are left. */
    val endCycle: Int
        get() = absolute(ptr.readInt(OProjectile.END_CYCLE))

    // On its spawn frame the client still holds the packet's delays and adds the cycle it next updates on, which
    // isn't known yet; adding the current cycle errs a few frames early, the safe side for anything dodging it.
    private fun absolute(stored: Int): Int {
        val now = Bootstrap.client.clientCycle
        return if (stored * 2 >= now) stored else now + stored
    }

    /** Where it was fired from, in world fine units (1/512 tile, like an entity's position). Windows clients only for now. */
    val originFineX: Int
        get() = ptr.readInt(OProjectile.ORIGIN_FINE_X)

    val originFineY: Int
        get() = ptr.readInt(OProjectile.ORIGIN_FINE_Y)

    /** Where it lands, in world fine units, fixed when it is fired. Windows clients only for now. */
    val destinationFineX: Int
        get() = ptr.readInt(OProjectile.DESTINATION_FINE_X)

    val destinationFineY: Int
        get() = ptr.readInt(OProjectile.DESTINATION_FINE_Y)

    /** The tile it was fired from, or null when it holds none. */
    val origin: Tile?
        get() = tileOf(originFineX, originFineY)

    /**
     * The tile it lands on: the ground tile it was aimed at, or where its locked-on target stood when it was fired.
     * Same world coordinates as `localPlayer.tile`, instances included; null when it holds none.
     */
    val destination: Tile?
        get() = tileOf(destinationFineX, destinationFineY)

    /** [origin] for Java, which cannot call the property's getter. */
    @JvmName("getOrigin")
    fun getOrigin(): Tile? = origin

    /** [destination] for Java, which cannot call the property's getter. */
    @JvmName("getDestination")
    fun getDestination(): Tile? = destination

    /** Whether it lands on ([x], [y]) on its own plane. */
    fun landsOn(x: Int, y: Int): Boolean = destination?.let { it.x == x && it.y == y } == true

    private fun tileOf(fineX: Int, fineY: Int): Tile? =
        if (fineX <= 0 || fineY <= 0) null else Tile.of(fineX shr 9, fineY shr 9, plane)

    val lockedToKind
        get() = (lockOnTarget ushr 16) and 0xff

    val lockedToServerIndex: Int
        get() {
            val target = lockOnTarget
            val kind = (target ushr 16) and 0xff
            return if (kind == TARGET_NPC || kind == TARGET_PLAYER) target and 0xffff else -1
        }

    fun lockedOnto(pathingEntity: PathingEntity): Boolean {
        val kind = when (pathingEntity) {
            is NPC -> TARGET_NPC
            is Player -> TARGET_PLAYER
            else -> return false
        }
        val target = lockOnTarget
        return (target ushr 16) and 0xff == kind && target and 0xffff == pathingEntity.serverIndex
    }
}
