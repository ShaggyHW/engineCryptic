package com.projectx.game.memory

import com.projectx.game.platform.PlatformMemory
import java.lang.foreign.AddressLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED

/**
 * Reads native memory through [PlatformMemory]: a range the kernel won't read throws [MemoryReadException] instead
 * of segfaulting the client the way a direct `MemorySegment.get` does. A null pointer (below the first page) reads as
 * null, since that means "no object" rather than a fault. One syscall per read; [snapshotInto] reads a struct at once.
 */
object SafeNativeAccess {

    private const val MIN_PLAUSIBLE_ADDR = 0x1000L
    private const val MAX_SNAPSHOT_BYTES = 16L * 1024 * 1024  // 16 MiB safety cap

    /**
     * Heap-backed [MemorySegment]s from [MemorySegment.ofArray] only support 1-byte
     * alignment, so any `.get(LAYOUT, off)` with a layout demanding >1-byte alignment
     * throws. x86-64 handles unaligned reads natively, so we expose unaligned variants
     * and use them everywhere we read snapshots.
     */
    val ADDRESS_UNALIGNED: AddressLayout = ValueLayout.ADDRESS.withByteAlignment(1)

    /**
     * Copies `[addr, addr+size)` into a JVM-owned array wrapped as a [MemorySegment]; null for a null pointer or a
     * size out of range, and [MemoryReadException] when the kernel refuses the read.
     */
    fun snapshotInto(addr: Long, size: Long): MemorySegment? {
        if (addr < MIN_PLAUSIBLE_ADDR || size <= 0 || size > MAX_SNAPSHOT_BYTES) return null
        val intSize = size.toInt()
        val bytes = ByteArray(intSize)
        PlatformMemory.read(addr, bytes, intSize)
        return MemorySegment.ofArray(bytes)
    }

    fun readByte(addr: Long): Byte? = snapshotInto(addr, 1L)?.get(JAVA_BYTE, 0L)
    fun readShort(addr: Long): Short? = snapshotInto(addr, 2L)?.get(JAVA_SHORT_UNALIGNED, 0L)
    fun readInt(addr: Long): Int? = snapshotInto(addr, 4L)?.get(JAVA_INT_UNALIGNED, 0L)
    fun readLong(addr: Long): Long? = snapshotInto(addr, 8L)?.get(JAVA_LONG_UNALIGNED, 0L)
    fun readFloat(addr: Long): Float? = snapshotInto(addr, 4L)?.get(JAVA_FLOAT_UNALIGNED, 0L)
    fun readPointer(addr: Long): Long? = snapshotInto(addr, 8L)?.get(ADDRESS_UNALIGNED, 0L)?.address()

    /** True when `[addr, addr+size)` is a plausible range that reads; throws [MemoryReadException] when it doesn't. */
    fun isReadable(addr: Long, size: Long): Boolean = snapshotInto(addr, size) != null
}
