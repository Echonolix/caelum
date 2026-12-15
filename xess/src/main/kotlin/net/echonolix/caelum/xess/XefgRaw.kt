package net.echonolix.caelum.xess

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*

public typealias XefgResourceValidity = net.echonolix.caelum.xess.enums.XefgResourceValidity
public typealias XefgResourceType = net.echonolix.caelum.xess.enums.XefgResourceType
public typealias XefgInitFlag = net.echonolix.caelum.xess.enums.XefgInitFlag
public typealias XefgResult = net.echonolix.caelum.xess.enums.XefgResult
public typealias XefgUiMode = net.echonolix.caelum.xess.enums.XefgUiMode
public typealias XefgUiCompositionState = net.echonolix.caelum.xess.enums.XefgUiCompositionState
public typealias XefgLogLevel = XessLogLevel

/** The uint8_t pipeline blocking flag uses JAVA_BYTE. REFIID is an address in this Windows x64 ABI. */
public enum class XefgFunction(vararg args: MemoryLayout) {
    xefgSwapChainGetVersion(ADDRESS),
    xefgSwapChainGetProperties(ADDRESS, ADDRESS),
    xefgSwapChainTagFrameConstants(ADDRESS, JAVA_INT, ADDRESS),
    xefgSwapChainSetEnabled(ADDRESS, JAVA_INT),
    xefgSwapChainSetPresentId(ADDRESS, JAVA_INT),
    xefgSwapChainGetLastPresentStatus(ADDRESS, ADDRESS),
    xefgSwapChainSetLoggingCallback(ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
    xefgSwapChainDestroy(ADDRESS),
    xefgSwapChainSetLatencyReduction(ADDRESS, ADDRESS),
    xefgSwapChainSetSceneChangeThreshold(ADDRESS, JAVA_FLOAT),
    xefgSwapChainGetPipelineBuildStatus(ADDRESS),
    xefgSwapChainSetNumInterpolatedFrames(ADDRESS, JAVA_INT),
    xefgSwapChainSetUiCompositionState(ADDRESS, JAVA_INT),
    xefgSwapChainD3D12CreateContext(ADDRESS, ADDRESS),
    xefgSwapChainD3D12BuildPipelines(ADDRESS, ADDRESS, JAVA_BYTE, JAVA_INT),
    xefgSwapChainD3D12GetProperties(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
    xefgSwapChainD3D12InitFromSwapChain(ADDRESS, ADDRESS, ADDRESS),
    xefgSwapChainD3D12InitFromSwapChainDesc(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    xefgSwapChainD3D12GetSwapChainPtr(ADDRESS, ADDRESS, ADDRESS),
    xefgSwapChainD3D12TagFrameResource(ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
    xefgSwapChainD3D12SetDescriptorHeap(ADDRESS, ADDRESS, JAVA_INT),
    xefgSwapChainD3D12UpdateExternalHeapOnResize(ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG),
    xefgSwapChainD3D12GetInitializationParameters(ADDRESS, ADDRESS);

    public val descriptor: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, *args)
}

public class XefgException(public val function: XefgFunction, public val code: Int) : IllegalStateException(
    "${function.name} returned ${XefgResult.entries.firstOrNull { it.value == code }?.name ?: "unknown XeSS-FG status"} ($code)",
)

internal fun Int.checkXefg(function: XefgFunction): Int {
    if (this < 0) throw XefgException(function, this)
    return this
}

/** Direct XeSS-FG functions. The raw caller owns all handles, COM transfers, callbacks and pointed-to storage. */
public class XefgRaw internal constructor(private val library: IntelOptionalLibrary) {
    public fun xefgSwapChainGetVersion(out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainGetVersion].invokeExact(out) as Int

    public fun xefgSwapChainGetProperties(context: MemorySegment, out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainGetProperties].invokeExact(context, out) as Int

    public fun xefgSwapChainTagFrameConstants(context: MemorySegment, id: Int, constants: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainTagFrameConstants].invokeExact(context, id, constants) as Int

    public fun xefgSwapChainSetEnabled(context: MemorySegment, enable: Int): Int =
        library[XefgFunction.xefgSwapChainSetEnabled].invokeExact(context, enable) as Int

    public fun xefgSwapChainSetPresentId(context: MemorySegment, id: Int): Int =
        library[XefgFunction.xefgSwapChainSetPresentId].invokeExact(context, id) as Int

    public fun xefgSwapChainGetLastPresentStatus(context: MemorySegment, out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainGetLastPresentStatus].invokeExact(context, out) as Int

    public fun xefgSwapChainSetLoggingCallback(
        context: MemorySegment, level: Int, callback: MemorySegment, userData: MemorySegment,
    ): Int = library[XefgFunction.xefgSwapChainSetLoggingCallback].invokeExact(context, level, callback, userData) as Int

    public fun xefgSwapChainDestroy(context: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainDestroy].invokeExact(context) as Int

    public fun xefgSwapChainSetLatencyReduction(context: MemorySegment, xell: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainSetLatencyReduction].invokeExact(context, xell) as Int

    public fun xefgSwapChainSetSceneChangeThreshold(context: MemorySegment, threshold: Float): Int =
        library[XefgFunction.xefgSwapChainSetSceneChangeThreshold].invokeExact(context, threshold) as Int

    public fun xefgSwapChainGetPipelineBuildStatus(context: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainGetPipelineBuildStatus].invokeExact(context) as Int

    public fun xefgSwapChainSetNumInterpolatedFrames(context: MemorySegment, count: Int): Int =
        library[XefgFunction.xefgSwapChainSetNumInterpolatedFrames].invokeExact(context, count) as Int

    public fun xefgSwapChainSetUiCompositionState(context: MemorySegment, state: Int): Int =
        library[XefgFunction.xefgSwapChainSetUiCompositionState].invokeExact(context, state) as Int

    public fun xefgSwapChainD3D12CreateContext(device: MemorySegment, out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainD3D12CreateContext].invokeExact(device, out) as Int

    public fun xefgSwapChainD3D12BuildPipelines(context: MemorySegment, cache: MemorySegment, blocking: Byte, flags: Int): Int =
        library[XefgFunction.xefgSwapChainD3D12BuildPipelines].invokeExact(context, cache, blocking, flags) as Int

    public fun xefgSwapChainD3D12GetProperties(
        context: MemorySegment, params: MemorySegment, width: Int, height: Int, format: Int, out: MemorySegment,
    ): Int = library[XefgFunction.xefgSwapChainD3D12GetProperties].invokeExact(context, params, width, height, format, out) as Int

    public fun xefgSwapChainD3D12InitFromSwapChain(context: MemorySegment, queue: MemorySegment, params: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainD3D12InitFromSwapChain].invokeExact(context, queue, params) as Int

    public fun xefgSwapChainD3D12InitFromSwapChainDesc(
        context: MemorySegment, window: MemorySegment, description: MemorySegment, fullscreen: MemorySegment,
        queue: MemorySegment, factory: MemorySegment, params: MemorySegment,
    ): Int = library[XefgFunction.xefgSwapChainD3D12InitFromSwapChainDesc]
        .invokeExact(context, window, description, fullscreen, queue, factory, params) as Int

    public fun xefgSwapChainD3D12GetSwapChainPtr(context: MemorySegment, iid: MemorySegment, out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainD3D12GetSwapChainPtr].invokeExact(context, iid, out) as Int

    public fun xefgSwapChainD3D12TagFrameResource(
        context: MemorySegment, commandList: MemorySegment, id: Int, resource: MemorySegment,
    ): Int = library[XefgFunction.xefgSwapChainD3D12TagFrameResource].invokeExact(context, commandList, id, resource) as Int

    public fun xefgSwapChainD3D12SetDescriptorHeap(context: MemorySegment, heap: MemorySegment, byteOffset: Int): Int =
        library[XefgFunction.xefgSwapChainD3D12SetDescriptorHeap].invokeExact(context, heap, byteOffset) as Int

    public fun xefgSwapChainD3D12UpdateExternalHeapOnResize(
        context: MemorySegment, buffer: MemorySegment, bufferOffset: Long, texture: MemorySegment, textureOffset: Long,
    ): Int = library[XefgFunction.xefgSwapChainD3D12UpdateExternalHeapOnResize]
        .invokeExact(context, buffer, bufferOffset, texture, textureOffset) as Int

    public fun xefgSwapChainD3D12GetInitializationParameters(context: MemorySegment, out: MemorySegment): Int =
        library[XefgFunction.xefgSwapChainD3D12GetInitializationParameters].invokeExact(context, out) as Int

    public companion object {
        public val LOG_CALLBACK_DESCRIPTOR: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS)
        public const val USE_MAX_SUPPORTED_INTERPOLATED_FRAMES: Int = -1
    }
}
