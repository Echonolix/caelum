package net.echonolix.caelum.dlss.streamline

/** Negative codes belong to the bridge. All SDK values are the original sl::Result. */
public enum class SlCode(public val value: Int) {
    INVALID_ARGUMENT(-1), WRONG_OWNER(-2), DLL(-3), SIGNATURE(-4), SYMBOL(-5), EXCEPTION(-6), COM(-7), TOKEN(-8),
    OK(0), IO(1), DRIVER_OUT_OF_DATE(2), OS_OUT_OF_DATE(3), OS_DISABLED_HWS(4), DEVICE_NOT_CREATED(5),
    NO_SUPPORTED_ADAPTER_FOUND(6), ADAPTER_NOT_SUPPORTED(7), NO_PLUGINS(8), VULKAN_API(9), DXGI_API(10),
    D3D_API(11), NRD_API(12), NVAPI(13), REFLEX_API(14), NGX_FAILED(15), JSON_PARSING(16), MISSING_PROXY(17),
    MISSING_RESOURCE_STATE(18), INVALID_INTEGRATION(19), MISSING_INPUT_PARAMETER(20), NOT_INITIALIZED(21),
    COMPUTE_FAILED(22), INIT_NOT_CALLED(23), EXCEPTION_HANDLER(24), INVALID_PARAMETER(25), MISSING_CONSTANTS(26),
    DUPLICATED_CONSTANTS(27), MISSING_OR_INVALID_API(28), COMMON_CONSTANTS_MISSING(29), UNSUPPORTED_INTERFACE(30),
    FEATURE_MISSING(31), FEATURE_NOT_SUPPORTED(32), FEATURE_MISSING_HOOKS(33), FEATURE_FAILED_TO_LOAD(34),
    FEATURE_WRONG_PRIORITY(35), FEATURE_MISSING_DEPENDENCY(36), FEATURE_MANAGER_INVALID_STATE(37), INVALID_STATE(38),
    WARN_OUT_OF_VRAM(39);

    public companion object {
        public fun fromRaw(result: Int): SlCode? = entries.firstOrNull { it.value == result }
    }
}

public class StreamlineException(
    public val operation: String,
    public val result: Int,
    public val detail: String,
) : IllegalStateException("$operation returned $result (${SlCode.fromRaw(result)}), $detail")

public enum class SlBackend { D3D12, VULKAN }
public enum class SlFeature(public val value: Int) { DLSS(0), REFLEX(3), PCL(4), DLSS_G(1000) }

public data class SlVersion(public val major: Int, public val minor: Int, public val build: Int) {
    override fun toString(): String = "$major.$minor.$build"
}

public data class SlFeatureVersion(public val streamline: SlVersion, public val ngx: SlVersion)
public data class SlSupport(public val result: Int) {
    public val supported: Boolean get() = result == 0
    public val code: SlCode? get() = SlCode.fromRaw(result)
}

public data class SlRequirements(
    public val flags: Int,
    public val maxNumCpuThreads: Int,
    public val maxNumViewports: Int,
    public val requiredTags: List<Int>,
    public val osVersionDetected: SlVersion,
    public val osVersionRequired: SlVersion,
    public val driverVersionDetected: SlVersion,
    public val driverVersionRequired: SlVersion,
    public val vkNumComputeQueuesRequired: Int,
    public val vkNumGraphicsQueuesRequired: Int,
    public val vkNumOpticalFlowQueuesRequired: Int,
    public val vkDeviceExtensions: List<String>,
    public val vkInstanceExtensions: List<String>,
    public val vkFeatures12: List<String>,
    public val vkFeatures13: List<String>,
) {
    public val d3d12Supported: Boolean get() = flags and 2 != 0
    public val vulkanSupported: Boolean get() = flags and 4 != 0
    public val vsyncOffRequired: Boolean get() = flags and 8 != 0
    public val hardwareSchedulingRequired: Boolean get() = flags and 16 != 0
}

public enum class SlReflexMode(public val value: Int) { OFF(0), LOW_LATENCY(1), BOOST(2) }
public enum class SlHotKey(public val value: Int) { PING_MESSAGE(0), F13(0x7c), F14(0x7d), F15(0x7e) }
public enum class SlMarker(public val value: Int) {
    SIMULATION_START(0), SIMULATION_END(1), RENDER_SUBMIT_START(2), RENDER_SUBMIT_END(3),
    PRESENT_START(4), PRESENT_END(5), TRIGGER_FLASH(7), PC_LATENCY_PING(8),
    OUT_OF_BAND_RENDER_SUBMIT_START(9), OUT_OF_BAND_RENDER_SUBMIT_END(10),
    OUT_OF_BAND_PRESENT_START(11), OUT_OF_BAND_PRESENT_END(12), CONTROLLER_INPUT_SAMPLE(13),
    DELTA_T_CALCULATION(14), LATE_WARP_PRESENT_START(15), LATE_WARP_PRESENT_END(16), CAMERA_CONSTRUCTED(17),
    LATE_WARP_RENDER_SUBMIT_START(18), LATE_WARP_RENDER_SUBMIT_END(19),
    VENDOR_INTERNAL_ASYNC_PRESENT_START(20), VENDOR_INTERNAL_ASYNC_PRESENT_END(21), NUM_PRESENTS_IN_BATCH(22),
}

public data class SlPclState(public val statsWindowMessage: Int)
public data class SlReflexState(
    public val lowLatencyAvailable: Boolean,
    public val latencyReportAvailable: Boolean,
    public val statsWindowMessage: Int,
    public val flashIndicatorDriverControlled: Boolean,
    public val reports: List<SlReflexReport>,
)

/** Raw SDK timing records, including unused entries. Read only if latencyReportAvailable is true. */
public data class SlReflexReport(
    public val frameId: ULong,
    public val inputSampleTime: ULong,
    public val simStartTime: ULong,
    public val simEndTime: ULong,
    public val renderSubmitStartTime: ULong,
    public val renderSubmitEndTime: ULong,
    public val presentStartTime: ULong,
    public val presentEndTime: ULong,
    public val driverStartTime: ULong,
    public val driverEndTime: ULong,
    public val osRenderQueueStartTime: ULong,
    public val osRenderQueueEndTime: ULong,
    public val gpuRenderStartTime: ULong,
    public val gpuRenderEndTime: ULong,
    public val gpuActiveRenderTimeUs: UInt,
    public val gpuFrameTimeUs: UInt,
    public val cameraConstructedTime: ULong,
    public val crossAdapterCopyTimeUs: UInt,
)

public class SlCamera(public val worldToView: FloatArray, public val viewToClip: FloatArray) {
    init {
        require(worldToView.size == 16 && viewToClip.size == 16)
    }
}
