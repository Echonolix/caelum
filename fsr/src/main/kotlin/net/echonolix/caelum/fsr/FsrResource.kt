package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.enums.FfxApiResourceType.*
import net.echonolix.caelum.fsr.enums.FfxApiResourceUsage.*
import net.echonolix.caelum.fsr.enums.FfxApiSurfaceFormat.*
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.MemorySegment

/** A value copy of the fields read by AMD's resource registration helpers. */
public data class FsrResourceDescription(
    public val type: UInt,
    public val format: UInt,
    public val width: UInt,
    public val height: UInt,
    public val depth: UInt,
    public val mipCount: UInt,
    public val usage: UInt,
    public val flags: UInt = 0u,
) {
    internal fun write(out: NPointer<FfxApiResourceDescription>) {
        out.type = type
        out.format = format
        out.width = width
        out.height = height
        out.depth = depth
        out.mipCount = mipCount
        out.usage = usage
        out.flags = flags
    }
}

/** A borrowed binding. No COM reference or Vulkan ownership is transferred. */
public class FsrResource internal constructor(
    private val owner: Any,
    private val address: Long,
    private val resource: ComRef<*>?,
    public val description: FsrResourceDescription,
    public val state: UInt,
) {
    /** Reflect an application-recorded barrier. This does not record or submit commands. */
    public fun withState(state: UInt): FsrResource = FsrResource(owner, address, resource, description, state)

    internal fun aliases(other: FsrResource): Boolean = address == other.address

    internal fun write(context: Any, out: NPointer<FfxApiResource>, extent: FsrExtent, output: Boolean = false) {
        require(owner === context) { "Cannot share an FSR resource binding across contexts or devices" }
        require(description.width >= extent.width.toUInt() && description.height >= extent.height.toUInt()) {
            "Resource is too small for $extent"
        }
        if (output) {
            require(description.usage and FFX_API_RESOURCE_USAGE_UAV.value.toUInt() != 0u) { "Output must support UAV writes" }
        }
        out.resource = (resource?.segment ?: MemorySegment.ofAddress(address)).pointer()
        out.state = state
        description.write(out.description)
    }
}

/** Kotlin equivalents of the inline helpers. These are not DLL exports. */
public object FsrResources {
    public fun surfaceFormatDX12(dxgiFormat: Int): UInt = dxSurfaceFormat(dxgiFormat)
    public fun surfaceFormatVK(vkFormat: Int): UInt = vkSurfaceFormat(vkFormat)

    public fun gammaFormat(format: UInt): UInt = when (format.toInt()) {
        FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM.value -> FFX_API_SURFACE_FORMAT_R8G8B8A8_SRGB.value.toUInt()
        FFX_API_SURFACE_FORMAT_B8G8R8A8_UNORM.value -> FFX_API_SURFACE_FORMAT_B8G8R8A8_SRGB.value.toUInt()
        else -> format
    }

    public fun isDepthFormat(vkFormat: Int): Boolean = vkFormat in 124..130 && vkFormat != 127
    public fun isStencilFormat(vkFormat: Int): Boolean = vkFormat in 127..130

    public fun describeDX12(
        dimension: Int, format: Int, width: ULong, height: UInt, depthOrArraySize: UInt, mipLevels: UInt,
        flags: UInt, additionalUsage: UInt = 0u,
    ): FsrResourceDescription {
        if (dimension == 0) return FsrResourceDescription(0u, 0u, 0u, 0u, 0u, 0u, 0u)
        val buffer = dimension == 1
        val type = when (dimension) {
            2 -> FFX_API_RESOURCE_TYPE_TEXTURE1D
            3 -> if (depthOrArraySize == 6u) FFX_API_RESOURCE_TYPE_TEXTURE_CUBE else FFX_API_RESOURCE_TYPE_TEXTURE2D
            4 -> FFX_API_RESOURCE_TYPE_TEXTURE3D
            else -> FFX_API_RESOURCE_TYPE_BUFFER
        }
        var usage = additionalUsage
        if (buffer || flags and 4u != 0u) usage = usage or FFX_API_RESOURCE_USAGE_UAV.value.toUInt()
        if (!buffer) {
            when (format) {
                55, 40 -> usage = usage or FFX_API_RESOURCE_USAGE_DEPTHTARGET.value.toUInt()
                45, 20 -> usage = usage or FFX_API_RESOURCE_USAGE_DEPTHTARGET.value.toUInt() or
                    FFX_API_RESOURCE_USAGE_STENCILTARGET.value.toUInt()
            }
        }
        return FsrResourceDescription(
            type.value.toUInt(), dxSurfaceFormat(format), width.toUInt(), height,
            if (buffer) 0u else depthOrArraySize, if (buffer) 0u else mipLevels, usage,
        )
    }

    public fun describeImageVK(
        imageType: Int, format: Int, width: UInt, height: UInt, depth: UInt,
        mipLevels: UInt, arrayLayers: UInt, flags: UInt, usage: UInt, additionalUsage: UInt = 0u,
    ): FsrResourceDescription {
        var applied = additionalUsage
        if (isDepthFormat(format)) applied = applied or FFX_API_RESOURCE_USAGE_DEPTHTARGET.value.toUInt()
        if (isStencilFormat(format)) applied = applied or FFX_API_RESOURCE_USAGE_STENCILTARGET.value.toUInt()
        if (usage and 8u != 0u) applied = applied or FFX_API_RESOURCE_USAGE_UAV.value.toUInt()
        val vkFormat = vkSurfaceFormat(format)
        val surface = if (flags and 8u != 0u) gammaFormat(vkFormat) else vkFormat
        val arrayView = additionalUsage and FFX_API_RESOURCE_USAGE_ARRAYVIEW.value.toUInt() != 0u
        val type = when (imageType) {
            0 -> FFX_API_RESOURCE_TYPE_TEXTURE1D
            1 -> if (!arrayView && flags and 16u != 0u) FFX_API_RESOURCE_TYPE_TEXTURE_CUBE else FFX_API_RESOURCE_TYPE_TEXTURE2D
            2 -> FFX_API_RESOURCE_TYPE_TEXTURE3D
            else -> FFX_API_RESOURCE_TYPE_BUFFER
        }
        val layers = when (imageType) { 1 -> arrayLayers; 2 -> depth; else -> 0u }
        return FsrResourceDescription(type.value.toUInt(), surface, width, height, layers, mipLevels, applied)
    }

    public fun describeBufferVK(size: ULong, usage: UInt, additionalUsage: UInt = 0u): FsrResourceDescription {
        var applied = additionalUsage
        if (usage and 0x20u != 0u) applied = applied or FFX_API_RESOURCE_USAGE_UAV.value.toUInt()
        if (usage and 0x100u != 0u) applied = applied or FFX_API_RESOURCE_USAGE_INDIRECT.value.toUInt()
        return FsrResourceDescription(FFX_API_RESOURCE_TYPE_BUFFER.value.toUInt(), 0u, size.toUInt(), 0u, 0u, 0u, applied)
    }
}
