package net.echonolix.caelum.fsr.handles

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.fsr.FsrFunctions
import net.echonolix.caelum.fsr.structs.FfxAllocationCallbacks
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS

/** Borrowed ffxContext (void*). Native API calls take the address of its cell instead. */
@JvmInline
public value class FfxContext internal constructor(public val nativeValue: Long)

/** Caller-owned storage for one ffxContext. Use the allocating function table for every operation. */
public class FfxContextCell internal constructor(
    private val table: FsrFunctions,
    private val storage: MemorySegment,
) {
    internal var callbacks: NPointer<FfxAllocationCallbacks>? = null

    public val value: FfxContext?
        get() = if (callbacks == null) null else FfxContext(storage.get(ADDRESS, 0L).address())

    internal fun checked(owner: FsrFunctions, live: Boolean): MemorySegment {
        require(table === owner) { "FFX context belongs to a different runtime" }
        check(storage.scope().isAlive) { "FFX context storage has expired" }
        check((callbacks != null) == live) { "Unexpected FFX context lifetime" }
        return storage
    }
}
