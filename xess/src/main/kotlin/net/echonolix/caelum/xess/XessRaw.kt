package net.echonolix.caelum.xess

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BOOLEAN
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/**
 * Exact Windows x64 signatures. Every function returns the 32-bit xess_result_t.
 * Pointer arguments always use ADDRESS, including Vk non-dispatchable handles on this target.
 */
public enum class XessFunction(vararg arguments: MemoryLayout) {
    xessGetVersion(ADDRESS),
    xessGetIntelXeFXVersion(ADDRESS, ADDRESS),
    xessGetProperties(ADDRESS, ADDRESS, ADDRESS),
    xessGetInputResolution(ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
    xessGetOptimalInputResolution(ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
    xessGetJitterScale(ADDRESS, ADDRESS, ADDRESS),
    xessGetVelocityScale(ADDRESS, ADDRESS, ADDRESS),
    xessDestroyContext(ADDRESS),
    xessSetJitterScale(ADDRESS, JAVA_FLOAT, JAVA_FLOAT),
    xessSetVelocityScale(ADDRESS, JAVA_FLOAT, JAVA_FLOAT),
    xessSetExposureMultiplier(ADDRESS, JAVA_FLOAT),
    xessGetExposureMultiplier(ADDRESS, ADDRESS),
    xessSetMaxResponsiveMaskValue(ADDRESS, JAVA_FLOAT),
    xessGetMaxResponsiveMaskValue(ADDRESS, ADDRESS),
    xessSetLoggingCallback(ADDRESS, JAVA_INT, ADDRESS),
    xessIsOptimalDriver(ADDRESS),
    xessForceLegacyScaleFactors(ADDRESS, JAVA_BOOLEAN),
    xessGetPipelineBuildStatus(ADDRESS),

    xessD3D12CreateContext(ADDRESS, ADDRESS),
    xessD3D12BuildPipelines(ADDRESS, ADDRESS, JAVA_BOOLEAN, JAVA_INT),
    xessD3D12Init(ADDRESS, ADDRESS),
    xessD3D12GetInitParams(ADDRESS, ADDRESS),
    xessD3D12Execute(ADDRESS, ADDRESS, ADDRESS),

    xessVKGetRequiredInstanceExtensions(ADDRESS, ADDRESS, ADDRESS),
    xessVKGetRequiredDeviceExtensions(ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    xessVKGetRequiredDeviceFeatures(ADDRESS, ADDRESS, ADDRESS),
    xessVKCreateContext(ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    xessVKBuildPipelines(ADDRESS, ADDRESS, JAVA_BOOLEAN, JAVA_INT),
    xessVKInit(ADDRESS, ADDRESS),
    xessVKGetInitParams(ADDRESS, ADDRESS),
    xessVKExecute(ADDRESS, ADDRESS, ADDRESS);

    public val descriptor: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, *arguments)
}

/**
 * C entry points bound solely to this runtime's library. All result codes, including unknown
 * values, are returned unchanged. The caller owns raw contexts and all argument lifetimes,
 * including callback stubs, and must destroy its contexts before closing the runtime.
 * Do not destroy or reconfigure a managed context through the raw interface.
 */
public class XessRaw internal constructor(private val runtime: XessRuntime, private val lookup: SymbolLookup) {
    private val handles = arrayOfNulls<MethodHandle>(XessFunction.entries.size)

    internal fun resolve(function: XessFunction): MethodHandle {
        runtime.requireOpen()
        handles[function.ordinal]?.let { return it }
        val address = lookup.find(function.name).orElseThrow {
            XessLoadException("Missing XeSS symbol ${function.name} in ${runtime.path}")
        }
        val handle = Linker.nativeLinker().downcallHandle(address, function.descriptor)
        handles[function.ordinal] = handle
        return handle
    }

    public fun xessGetVersion(version: MemorySegment): Int =
        resolve(XessFunction.xessGetVersion).invokeExact(version) as Int

    public fun xessGetIntelXeFXVersion(context: MemorySegment, version: MemorySegment): Int =
        resolve(XessFunction.xessGetIntelXeFXVersion).invokeExact(context, version) as Int

    public fun xessGetProperties(context: MemorySegment, output: MemorySegment, properties: MemorySegment): Int =
        resolve(XessFunction.xessGetProperties).invokeExact(context, output, properties) as Int

    public fun xessGetInputResolution(context: MemorySegment, output: MemorySegment, quality: Int, input: MemorySegment): Int =
        resolve(XessFunction.xessGetInputResolution).invokeExact(context, output, quality, input) as Int

    public fun xessGetOptimalInputResolution(
        context: MemorySegment, output: MemorySegment, quality: Int,
        optimal: MemorySegment, minimum: MemorySegment, maximum: MemorySegment,
    ): Int = resolve(XessFunction.xessGetOptimalInputResolution)
        .invokeExact(context, output, quality, optimal, minimum, maximum) as Int

    public fun xessGetJitterScale(context: MemorySegment, x: MemorySegment, y: MemorySegment): Int =
        resolve(XessFunction.xessGetJitterScale).invokeExact(context, x, y) as Int

    public fun xessGetVelocityScale(context: MemorySegment, x: MemorySegment, y: MemorySegment): Int =
        resolve(XessFunction.xessGetVelocityScale).invokeExact(context, x, y) as Int

    public fun xessDestroyContext(context: MemorySegment): Int =
        resolve(XessFunction.xessDestroyContext).invokeExact(context) as Int

    public fun xessSetJitterScale(context: MemorySegment, x: Float, y: Float): Int =
        resolve(XessFunction.xessSetJitterScale).invokeExact(context, x, y) as Int

    public fun xessSetVelocityScale(context: MemorySegment, x: Float, y: Float): Int =
        resolve(XessFunction.xessSetVelocityScale).invokeExact(context, x, y) as Int

    public fun xessSetExposureMultiplier(context: MemorySegment, scale: Float): Int =
        resolve(XessFunction.xessSetExposureMultiplier).invokeExact(context, scale) as Int

    public fun xessGetExposureMultiplier(context: MemorySegment, scale: MemorySegment): Int =
        resolve(XessFunction.xessGetExposureMultiplier).invokeExact(context, scale) as Int

    public fun xessSetMaxResponsiveMaskValue(context: MemorySegment, value: Float): Int =
        resolve(XessFunction.xessSetMaxResponsiveMaskValue).invokeExact(context, value) as Int

    public fun xessGetMaxResponsiveMaskValue(context: MemorySegment, value: MemorySegment): Int =
        resolve(XessFunction.xessGetMaxResponsiveMaskValue).invokeExact(context, value) as Int

    public fun xessSetLoggingCallback(context: MemorySegment, level: Int, callback: MemorySegment): Int =
        resolve(XessFunction.xessSetLoggingCallback).invokeExact(context, level, callback) as Int

    public fun xessIsOptimalDriver(context: MemorySegment): Int =
        resolve(XessFunction.xessIsOptimalDriver).invokeExact(context) as Int

    public fun xessForceLegacyScaleFactors(context: MemorySegment, force: Boolean): Int =
        resolve(XessFunction.xessForceLegacyScaleFactors).invokeExact(context, force) as Int

    public fun xessGetPipelineBuildStatus(context: MemorySegment): Int =
        resolve(XessFunction.xessGetPipelineBuildStatus).invokeExact(context) as Int

    public fun xessD3D12CreateContext(device: MemorySegment, outContext: MemorySegment): Int =
        resolve(XessFunction.xessD3D12CreateContext).invokeExact(device, outContext) as Int

    public fun xessD3D12BuildPipelines(context: MemorySegment, library: MemorySegment, blocking: Boolean, flags: Int): Int =
        resolve(XessFunction.xessD3D12BuildPipelines).invokeExact(context, library, blocking, flags) as Int

    public fun xessD3D12Init(context: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessD3D12Init).invokeExact(context, params) as Int

    public fun xessD3D12GetInitParams(context: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessD3D12GetInitParams).invokeExact(context, params) as Int

    public fun xessD3D12Execute(context: MemorySegment, commandList: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessD3D12Execute).invokeExact(context, commandList, params) as Int

    public fun xessVKGetRequiredInstanceExtensions(count: MemorySegment, names: MemorySegment, minApi: MemorySegment): Int =
        resolve(XessFunction.xessVKGetRequiredInstanceExtensions).invokeExact(count, names, minApi) as Int

    public fun xessVKGetRequiredDeviceExtensions(
        instance: MemorySegment, physicalDevice: MemorySegment, count: MemorySegment, names: MemorySegment,
    ): Int = resolve(XessFunction.xessVKGetRequiredDeviceExtensions)
        .invokeExact(instance, physicalDevice, count, names) as Int

    public fun xessVKGetRequiredDeviceFeatures(instance: MemorySegment, physicalDevice: MemorySegment, head: MemorySegment): Int =
        resolve(XessFunction.xessVKGetRequiredDeviceFeatures).invokeExact(instance, physicalDevice, head) as Int

    public fun xessVKCreateContext(
        instance: MemorySegment, physicalDevice: MemorySegment, device: MemorySegment, outContext: MemorySegment,
    ): Int = resolve(XessFunction.xessVKCreateContext).invokeExact(instance, physicalDevice, device, outContext) as Int

    public fun xessVKBuildPipelines(context: MemorySegment, cache: MemorySegment, blocking: Boolean, flags: Int): Int =
        resolve(XessFunction.xessVKBuildPipelines).invokeExact(context, cache, blocking, flags) as Int

    public fun xessVKInit(context: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessVKInit).invokeExact(context, params) as Int

    public fun xessVKGetInitParams(context: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessVKGetInitParams).invokeExact(context, params) as Int

    public fun xessVKExecute(context: MemorySegment, commandBuffer: MemorySegment, params: MemorySegment): Int =
        resolve(XessFunction.xessVKExecute).invokeExact(context, commandBuffer, params) as Int

    public companion object {
        public val LOG_CALLBACK_DESCRIPTOR: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT)
    }
}
