package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.xess.structs.Xess2D
import net.echonolix.caelum.xess.structs.XessVersionInfo
import net.echonolix.caelum.xess.structs.major
import net.echonolix.caelum.xess.structs.minor
import net.echonolix.caelum.xess.structs.patch
import net.echonolix.caelum.xess.structs.reserved
import net.echonolix.caelum.xess.structs.x
import net.echonolix.caelum.xess.structs.y
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

public typealias XessQuality = net.echonolix.caelum.xess.enums.XessQuality
public typealias XessInitFlag = net.echonolix.caelum.xess.enums.XessInitFlag
public typealias XessResult = net.echonolix.caelum.xess.enums.XessResult
public typealias XessLogLevel = net.echonolix.caelum.xess.enums.XessLogLevel

public class XessLoadException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

public enum class XessBackend { D3D12, VULKAN }

public class XessException(
    public val function: XessFunction, public val code: Int, public val backend: XessBackend? = null,
) : IllegalStateException(
    "${backend ?: "XeSS"} ${function.name} returned " +
        "${XessResult.entries.firstOrNull { it.value == code }?.name ?: "unknown XeSS status"} ($code)",
)

internal fun Int.checkXess(function: XessFunction, backend: XessBackend? = null): Int {
    if (this == XessResult.SUCCESS.value) return this
    val api = backend ?: when {
        function.name.startsWith("xessD3D12") -> XessBackend.D3D12
        function.name.startsWith("xessVK") -> XessBackend.VULKAN
        else -> null
    }
    throw XessException(function, this, api)
}

public data class XessVersion(public val major: Int, public val minor: Int, public val patch: Int, public val reserved: Int) {
    override fun toString(): String = "$major.$minor.$patch"
}

public data class XessInstanceRequirements(public val minApiVersion: Int, public val extensions: List<String>)

public data class XessResolution(public val width: Int, public val height: Int)

public data class XessResolutionRange(
    public val optimal: XessResolution,
    public val minimum: XessResolution,
    public val maximum: XessResolution,
)

public data class XessProperties(
    public val requiredDescriptorCount: UInt,
    public val tempBufferHeapSize: ULong,
    public val tempTextureHeapSize: ULong,
)

/** Snapshot of the SDK's initialization parameters. Address values convey no ownership. */
public data class XessSettings(
    public val width: Int,
    public val height: Int,
    public val quality: XessQuality,
    public val flags: Int,
    public val creationNodeMask: UInt,
    public val visibleNodeMask: UInt,
    public val bufferHeapAddress: Long,
    public val bufferHeapOffset: ULong,
    public val textureHeapAddress: Long,
    public val textureHeapOffset: ULong,
    public val pipelineLibraryOrCacheAddress: Long,
)

public data class XessScale(public val x: Float, public val y: Float)

public data class XessCoordinate(public val x: UInt = 0u, public val y: UInt = 0u)

/** Texture origins in pixels. All coordinates default to the upper left. */
public data class XessOrigins(
    public val color: XessCoordinate = XessCoordinate(),
    public val velocity: XessCoordinate = XessCoordinate(),
    public val depth: XessCoordinate = XessCoordinate(),
    public val responsiveMask: XessCoordinate = XessCoordinate(),
    public val output: XessCoordinate = XessCoordinate(),
) {
    public companion object {
        public val ZERO: XessOrigins = XessOrigins()
    }
}

internal fun NPointer<Xess2D>.setOrigin(origin: XessCoordinate) {
    x = origin.x
    y = origin.y
}

internal fun NPointer<Xess2D>.setSize(width: Int, height: Int) {
    require(width > 0 && height > 0) { "Invalid XeSS output size ${width}x$height" }
    x = width.toUInt()
    y = height.toUInt()
}

internal fun MemorySegment.resolution(): XessResolution {
    val size = NPointer<Xess2D>(address())
    return XessResolution(size.x.toInt(), size.y.toInt())
}

internal fun Arena.outputSize(width: Int, height: Int): MemorySegment = allocate(Xess2D.layout).also {
    NPointer<Xess2D>(it.address()).setSize(width, height)
}

internal inline fun readVersion(query: (MemorySegment) -> Unit): XessVersion = Arena.ofConfined().use { arena ->
    val out = arena.allocate(XessVersionInfo.layout)
    query(out)
    val version = NPointer<XessVersionInfo>(out.address())
    XessVersion(version.major.toInt(), version.minor.toInt(), version.patch.toInt(), version.reserved.toInt())
}
