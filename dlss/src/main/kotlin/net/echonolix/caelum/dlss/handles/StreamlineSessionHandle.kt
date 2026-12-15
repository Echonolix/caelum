package net.echonolix.caelum.dlss.handles

import java.lang.foreign.MemorySegment

/** Opaque CslSession*. Shutdown precedes graphics destruction and close unloads the interposer. */
@JvmInline
public value class StreamlineSessionHandle(public val address: MemorySegment) {
    init { require(address.isNative && address.address() != 0L) }
}
