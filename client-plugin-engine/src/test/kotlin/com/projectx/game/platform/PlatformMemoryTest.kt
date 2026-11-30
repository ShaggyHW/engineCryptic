package com.projectx.game.platform

import com.projectx.game.memory.SafeNativeAccess
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_BYTE
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PlatformMemoryTest {
    // The first page is never mapped on either platform, so a read there is always refused.
    private val unmapped = 0x10L

    @Test
    fun `a mapped range reads back exactly`() {
        Arena.ofConfined().use { arena ->
            val segment = arena.allocate(16)
            for (i in 0 until 16) segment.set(JAVA_BYTE, i.toLong(), (i * 7).toByte())
            val read = ByteArray(16)
            PlatformMemory.read(segment.address(), read, 16)
            assertContentEquals(ByteArray(16) { (it * 7).toByte() }, read)
        }
    }

    @Test
    fun `an unreadable range throws with its address instead of reading as nothing`() {
        val failure = assertFailsWith<MemoryReadException> { PlatformMemory.read(unmapped, ByteArray(8), 8) }
        assertEquals(unmapped, failure.address)
        assertEquals(8, failure.length)
    }

    @Test
    fun `a snapshot of an unreadable range throws and a null pointer reads as absent`() {
        assertFailsWith<MemoryReadException> { SafeNativeAccess.snapshotInto(0x7FFF_0000_0000L, 8) }
        assertNull(SafeNativeAccess.snapshotInto(0L, 8))
    }
}
