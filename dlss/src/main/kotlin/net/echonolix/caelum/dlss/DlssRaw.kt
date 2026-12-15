package net.echonolix.caelum.dlss

import net.echonolix.caelum.dlss.handles.*
import net.echonolix.caelum.dlss.consts.CDL_ABI_VERSION
import net.echonolix.caelum.dlss.consts.CDL_SDK_VERSION
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/** Full native result. NGX success is 1, and the SDK tests a failure mask. */
@JvmInline
public value class DlssResult(public val bits: ULong) {
    public val ngxResult: UInt get() = bits.toUInt()
    public val bridgeError: Int get() = (bits shr 32).toInt()
    public val succeeded: Boolean get() = bridgeError == 0 && ngxSucceeded(ngxResult)

    public companion object {
        public fun ngxSucceeded(result: UInt): Boolean = (result and 0xfff00000u) != 0xbad00000u
    }
}

public class DlssException internal constructor(
    public val operation: String,
    public val ngxResult: UInt,
    public val bridgeError: Int,
    public val diagnostic: String,
) : IllegalStateException("$operation failed (NGX=0x${ngxResult.toString(16)}, bridge=$bridgeError) $diagnostic")

public class DlssAbiException internal constructor(message: String) : IllegalStateException(message)

/** A per-library C ABI table. All opaque handles, out-cells and descriptors use ADDRESS.
 * The caller of raw methods owns each returned object and must satisfy the C header contract.
 * Calls borrow the [DlssRuntime] and are valid only on its thread until it closes.
 */
public class DlssRaw internal constructor(private val lookup: SymbolLookup) {
    private val linker = Linker.nativeLinker()
    internal val descriptors = linkedMapOf<String, FunctionDescriptor>()

    private fun bind(name: String, type: FunctionDescriptor): MethodHandle {
        val symbol = lookup.find(name).orElseThrow { UnsatisfiedLinkError("Missing DLSS bridge export $name") }
        descriptors[name] = type
        return linker.downcallHandle(symbol, type)
    }

    private fun version(name: String, expected: Int): Int {
        val handle = bind(name, FunctionDescriptor.of(JAVA_INT))
        val actual = handle.invokeExact() as Int
        if (actual != expected) throw DlssAbiException("$name returned $actual, expected $expected")
        return actual
    }

    public val abiVersion: Int = version("cdl_abi_version", CDL_ABI_VERSION)
    public val sdkVersion: Int = version("cdl_sdk_version", CDL_SDK_VERSION)
    public val ngxVersion: Int = version("cdl_ngx_version", 0x15)

    private fun bind(name: String, count: Int): MethodHandle =
        bind(name, FunctionDescriptor.of(JAVA_LONG, *Array(count) { ADDRESS }))

    private val lastError = bind("cdl_last_error", FunctionDescriptor.of(ADDRESS))
    private val vkInstanceExtensions = bind("cdl_vk_instance_extensions", 2)
    private val vkDeviceExtensions = bind("cdl_vk_device_extensions", 4)
    private val vkRequirements = bind("cdl_vk_requirements", 4)
    private val dxRequirements = bind("cdl_d3d12_requirements", 3)
    private val vkInit = bind("cdl_init_vk", 3)
    private val dxInit = bind("cdl_init_d3d12", 3)
    private val getCaps = bind("cdl_get_capabilities", 2)
    private val readCaps = bind("cdl_read_capabilities", 3)
    private val optimal = bind("cdl_optimal", 3)
    private val stats = bind("cdl_stats", 3)
    private val allocate = bind("cdl_allocate", 2)
    private val vkCreate = bind("cdl_create_vk", 5)
    private val dxCreate = bind("cdl_create_d3d12", 5)
    private val vkEvaluate = bind("cdl_evaluate_vk", 5)
    private val dxEvaluate = bind("cdl_evaluate_d3d12", 5)
    private val vkDenoise = bind("cdl_evaluate_dlssd_vk", 5)
    private val dxDenoise = bind("cdl_evaluate_dlssd_d3d12", 5)
    private val release = bind("cdl_release", 2)
    private val destroy = bind("cdl_destroy", 2)
    private val shutdown = bind("cdl_shutdown", 1)

    /** Copies the thread-local UTF-8 text before the next bridge call can replace it. */
    public fun lastError(): String = (lastError.invokeExact() as MemorySegment).reinterpret(1024).getString(0)

    internal fun checked(operation: String, result: DlssResult): UInt {
        if (!result.succeeded) throw DlssException(operation, result.ngxResult, result.bridgeError, lastError())
        return result.ngxResult
    }

    public fun vulkanInstanceExtensions(project: MemorySegment, output: MemorySegment): DlssResult =
        DlssResult((vkInstanceExtensions.invokeExact(project, output) as Long).toULong())

    public fun vulkanDeviceExtensions(project: MemorySegment, instance: MemorySegment, physicalDevice: MemorySegment, output: MemorySegment): DlssResult =
        DlssResult((vkDeviceExtensions.invokeExact(project, instance, physicalDevice, output) as Long).toULong())

    public fun vulkanRequirements(project: MemorySegment, instance: MemorySegment, physicalDevice: MemorySegment, output: MemorySegment): DlssResult =
        DlssResult((vkRequirements.invokeExact(project, instance, physicalDevice, output) as Long).toULong())

    public fun d3d12Requirements(project: MemorySegment, adapter: MemorySegment, output: MemorySegment): DlssResult =
        DlssResult((dxRequirements.invokeExact(project, adapter, output) as Long).toULong())

    public fun initVulkan(project: MemorySegment, deviceInfo: MemorySegment, outSession: MemorySegment): DlssResult =
        DlssResult((vkInit.invokeExact(project, deviceInfo, outSession) as Long).toULong())

    public fun initD3D12(project: MemorySegment, device: MemorySegment, outSession: MemorySegment): DlssResult =
        DlssResult((dxInit.invokeExact(project, device, outSession) as Long).toULong())

    public fun getCapabilities(session: DlssSessionHandle, outParameters: MemorySegment): DlssResult =
        DlssResult((getCaps.invokeExact(session.address, outParameters) as Long).toULong())

    public fun readCapabilities(session: DlssSessionHandle, parameters: DlssParametersHandle, output: MemorySegment): DlssResult =
        DlssResult((readCaps.invokeExact(session.address, parameters.address, output) as Long).toULong())

    public fun optimalSettings(session: DlssSessionHandle, parameters: DlssParametersHandle, settings: MemorySegment): DlssResult =
        DlssResult((optimal.invokeExact(session.address, parameters.address, settings) as Long).toULong())

    public fun stats(session: DlssSessionHandle, parameters: DlssParametersHandle, output: MemorySegment): DlssResult =
        DlssResult((stats.invokeExact(session.address, parameters.address, output) as Long).toULong())

    public fun allocateParameters(session: DlssSessionHandle, outParameters: MemorySegment): DlssResult =
        DlssResult((allocate.invokeExact(session.address, outParameters) as Long).toULong())

    public fun createVulkan(session: DlssSessionHandle, command: MemorySegment, parameters: DlssParametersHandle, info: MemorySegment, outFeature: MemorySegment): DlssResult =
        DlssResult((vkCreate.invokeExact(session.address, command, parameters.address, info, outFeature) as Long).toULong())

    public fun createD3D12(session: DlssSessionHandle, command: MemorySegment, parameters: DlssParametersHandle, info: MemorySegment, outFeature: MemorySegment): DlssResult =
        DlssResult((dxCreate.invokeExact(session.address, command, parameters.address, info, outFeature) as Long).toULong())

    public fun evaluateVulkan(session: DlssSessionHandle, command: MemorySegment, feature: DlssFeatureHandle, frame: MemorySegment, images: MemorySegment): DlssResult =
        DlssResult((vkEvaluate.invokeExact(session.address, command, feature.address, frame, images) as Long).toULong())

    public fun evaluateD3D12(session: DlssSessionHandle, command: MemorySegment, feature: DlssFeatureHandle, frame: MemorySegment, images: MemorySegment): DlssResult =
        DlssResult((dxEvaluate.invokeExact(session.address, command, feature.address, frame, images) as Long).toULong())

    public fun evaluateDlssdVulkan(session: DlssSessionHandle, command: MemorySegment, feature: DlssFeatureHandle, frame: MemorySegment, inputs: MemorySegment): DlssResult =
        DlssResult((vkDenoise.invokeExact(session.address, command, feature.address, frame, inputs) as Long).toULong())

    public fun evaluateDlssdD3D12(session: DlssSessionHandle, command: MemorySegment, feature: DlssFeatureHandle, frame: MemorySegment, inputs: MemorySegment): DlssResult =
        DlssResult((dxDenoise.invokeExact(session.address, command, feature.address, frame, inputs) as Long).toULong())

    public fun releaseFeature(session: DlssSessionHandle, feature: DlssFeatureHandle): DlssResult =
        DlssResult((release.invokeExact(session.address, feature.address) as Long).toULong())

    public fun destroyParameters(session: DlssSessionHandle, parameters: DlssParametersHandle): DlssResult =
        DlssResult((destroy.invokeExact(session.address, parameters.address) as Long).toULong())

    public fun shutdown(session: DlssSessionHandle): DlssResult =
        DlssResult((shutdown.invokeExact(session.address) as Long).toULong())
}
