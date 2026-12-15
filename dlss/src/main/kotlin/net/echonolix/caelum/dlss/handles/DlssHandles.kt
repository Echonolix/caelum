package net.echonolix.caelum.dlss.handles

import java.lang.foreign.MemorySegment

/** Opaque CdlSession*. Raw callers balance a successful Init with Shutdown1. */
@JvmInline
public value class DlssSessionHandle(public val address: MemorySegment) {
    init { require(address.isNative && address.address() != 0L) }
}

/** Opaque CdlParameters*. Release each independently allocated table with destroyParameters. */
@JvmInline
public value class DlssParametersHandle(public val address: MemorySegment) {
    init { require(address.isNative && address.address() != 0L) }
}

/** Opaque CdlFeature*. The feature, its writable table and all resources outlive GPU work. */
@JvmInline
public value class DlssFeatureHandle(public val address: MemorySegment) {
    init { require(address.isNative && address.address() != 0L) }
}
