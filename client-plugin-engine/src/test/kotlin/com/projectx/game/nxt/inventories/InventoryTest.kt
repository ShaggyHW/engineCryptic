package com.projectx.game.nxt.inventories

import com.projectx.game.collision.NavpathTiles
import com.projectx.game.nxt.OInventory
import com.projectx.game.nxt.extent
import com.projectx.game.nxt.types.Vector.OVector
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import world.gregs.voidps.cache.ClientCacheDirs

/** Backpacks laid out as the client holds them after the server's full inventory update. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InventoryTest {
    private val arena = Arena.ofAuto()

    @BeforeAll
    fun openCache() {
        assumeTrue(ClientCacheDirs.resolve() != null, "no game cache on this machine")
        NavpathTiles.openClientCache()
    }

    @Test
    fun `a backpack sent only up to its last item still has its other slots free`() {
        val backpack = backpack(COINS, BREAD)
        assertEquals(28, backpack.capacity)
        assertEquals(2, backpack.usedSlots)
        assertEquals(26, backpack.freeSlots)
        assertFalse(backpack.isFull)
        assertFalse(backpack.isEmpty)
        assertEquals(BREAD, backpack[1]?.id)
        assertNull(backpack[2])
        assertNull(backpack[27])
        assertFailsWith<IndexOutOfBoundsException> { backpack[28] }
    }

    @Test
    fun `a backpack with every slot filled is full`() {
        val backpack = backpack(*IntArray(28) { BREAD })
        assertEquals(0, backpack.freeSlots)
        assertTrue(backpack.isFull)
    }

    @Test
    fun `a backpack the client has not built is empty, not full`() {
        val backpack = Inventory(MemorySegment.NULL, -1, -1, BACKPACK)
        assertEquals(28, backpack.freeSlots)
        assertTrue(backpack.isEmpty)
        assertFalse(backpack.isFull)
        assertNull(backpack[0])
    }

    private fun backpack(vararg ids: Int): Inventory {
        val items = arena.allocate(ITEM_STRIDE * ids.size.coerceAtLeast(1))
        ids.forEachIndexed { slot, id ->
            items.set(JAVA_INT, slot * ITEM_STRIDE, id)
            items.set(JAVA_INT, slot * ITEM_STRIDE + 4, 1)
        }
        val inventory = arena.allocate(OInventory.extent)
        inventory.set(JAVA_INT, OInventory.INVENTORY_ID, BACKPACK)
        vector(inventory, OInventory.INVENTORY_ITEMS, items, ids.size * ITEM_STRIDE)
        vector(inventory, OInventory.OBJ_VAR_DOMAINS, items, 0)
        return Inventory(inventory)
    }

    private fun vector(owner: MemorySegment, at: Long, elements: MemorySegment, bytes: Long) {
        owner.set(ADDRESS, at + OVector.VECTOR_BEGIN, elements)
        owner.set(ADDRESS, at + OVector.VECTOR_END, MemorySegment.ofAddress(elements.address() + bytes))
        owner.set(ADDRESS, at + OVector.VECTOR_CAPACITY, MemorySegment.ofAddress(elements.address() + bytes))
    }

    private companion object {
        const val BACKPACK = 93
        const val COINS = 995
        const val BREAD = 2309
        const val ITEM_STRIDE = 8L
    }
}
