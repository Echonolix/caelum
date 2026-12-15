package net.echonolix.caelum.fsr.unions

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NUInt32
import net.echonolix.caelum.NUnion
import net.echonolix.caelum.fsr.structs.FfxApiResourceDescription
import java.lang.foreign.MemoryLayout.PathElement.groupElement

// These anonymous unions each occupy one storage word of FfxApiResourceDescription.
// Keep generated offsets as the source of truth for views into a containing resource.
public object FfxApiWidthOrSize : NUnion.Impl<FfxApiWidthOrSize>(
    NUInt32.layout.withName("width"), NUInt32.layout.withName("size"),
)

public object FfxApiHeightOrStride : NUnion.Impl<FfxApiHeightOrStride>(
    NUInt32.layout.withName("height"), NUInt32.layout.withName("stride"),
)

public object FfxApiDepthOrAlignment : NUnion.Impl<FfxApiDepthOrAlignment>(
    NUInt32.layout.withName("depth"), NUInt32.layout.withName("alignment"),
)

private val widthOffset = FfxApiResourceDescription.layout.byteOffset(groupElement("width"))
private val heightOffset = FfxApiResourceDescription.layout.byteOffset(groupElement("height"))
private val depthOffset = FfxApiResourceDescription.layout.byteOffset(groupElement("depth"))

public val NPointer<FfxApiResourceDescription>.widthOrSize: NPointer<FfxApiWidthOrSize>
    get() = NPointer(_address + widthOffset)
public val NPointer<FfxApiResourceDescription>.heightOrStride: NPointer<FfxApiHeightOrStride>
    get() = NPointer(_address + heightOffset)
public val NPointer<FfxApiResourceDescription>.depthOrAlignment: NPointer<FfxApiDepthOrAlignment>
    get() = NPointer(_address + depthOffset)

public var NPointer<FfxApiWidthOrSize>.width: UInt
    get() = NUInt32.pointerGetValue(NPointer(_address)).toUInt()
    set(value) { NUInt32.pointerSetValue(NPointer(_address), value.toInt()) }
public var NPointer<FfxApiWidthOrSize>.size: UInt
    get() = width
    set(value) { width = value }

public var NPointer<FfxApiHeightOrStride>.height: UInt
    get() = NUInt32.pointerGetValue(NPointer(_address)).toUInt()
    set(value) { NUInt32.pointerSetValue(NPointer(_address), value.toInt()) }
public var NPointer<FfxApiHeightOrStride>.stride: UInt
    get() = height
    set(value) { height = value }

public var NPointer<FfxApiDepthOrAlignment>.depth: UInt
    get() = NUInt32.pointerGetValue(NPointer(_address)).toUInt()
    set(value) { NUInt32.pointerSetValue(NPointer(_address), value.toInt()) }
public var NPointer<FfxApiDepthOrAlignment>.alignment: UInt
    get() = depth
    set(value) { depth = value }
