package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.DlssQuality
import net.echonolix.caelum.dlss.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_LONG

public enum class SlDlssGMode(public val value: Int) { OFF(0), ON(1), AUTO(2), DYNAMIC(3) }
public enum class SlQueueParallelism(public val value: Int) { BLOCK_PRESENTING_QUEUE(0), BLOCK_NO_QUEUES(1) }

public object SlDlssGFlags {
    public const val SHOW_ONLY_INTERPOLATED_FRAME: Int = 1
    public const val DYNAMIC_RESOLUTION_ENABLED: Int = 2
    public const val REQUEST_VRAM_ESTIMATE: Int = 4
    public const val RETAIN_RESOURCES_WHEN_OFF: Int = 8
    public const val ENABLE_FULLSCREEN_MENU_DETECTION: Int = 16
}

public object SlDlssGStatus {
    public const val OK: Int = 0
    public const val RESOLUTION_TOO_LOW: Int = 1
    public const val REFLEX_NOT_DETECTED: Int = 2
    public const val HDR_FORMAT_NOT_SUPPORTED: Int = 4
    public const val COMMON_CONSTANTS_INVALID: Int = 8
    public const val BACK_BUFFER_INDEX_NOT_QUERIED: Int = 16
}

/** numFramesToGenerate counts interpolated frames only. Native formats are DXGI_FORMAT or VkFormat values. */
public data class SlDlssGOptions(
    public val mode: SlDlssGMode,
    public val numFramesToGenerate: Int = 1,
    public val flags: Int = 0,
    public val dynamicResWidth: Int = 0,
    public val dynamicResHeight: Int = 0,
    public val numBackBuffers: Int = 0,
    public val mvecDepthWidth: Int = 0,
    public val mvecDepthHeight: Int = 0,
    public val colorWidth: Int = 0,
    public val colorHeight: Int = 0,
    public val colorBufferFormat: Int = 0,
    public val mvecBufferFormat: Int = 0,
    public val depthBufferFormat: Int = 0,
    public val hudLessBufferFormat: Int = 0,
    public val uiBufferFormat: Int = 0,
    public val queueParallelismMode: SlQueueParallelism = SlQueueParallelism.BLOCK_PRESENTING_QUEUE,
    public val enableUserInterfaceRecomposition: Boolean = false,
    public val dynamicTargetFrameRate: Float = 0f,
) {
    init {
        require(numFramesToGenerate > 0 && flags and 31.inv() == 0)
        require((dynamicResWidth or dynamicResHeight or numBackBuffers or mvecDepthWidth or mvecDepthHeight or colorWidth or colorHeight) >= 0)
        require(dynamicTargetFrameRate.isFinite() && dynamicTargetFrameRate >= 0f)
        if (flags and SlDlssGFlags.DYNAMIC_RESOLUTION_ENABLED != 0) require(dynamicResWidth > 0 && dynamicResHeight > 0)
    }

    internal fun validate(backend: SlBackend, state: SlDlssGState?, reflex: Boolean) {
        require(backend == SlBackend.VULKAN || queueParallelismMode == SlQueueParallelism.BLOCK_PRESENTING_QUEUE)
        if (mode == SlDlssGMode.OFF) return
        check(reflex) { "Enable Reflex before enabling DLSS-G" }
        if (mode == SlDlssGMode.DYNAMIC) {
            require(backend == SlBackend.D3D12) { "Dynamic multi-frame generation requires D3D12" }
            check(state?.isDynamicMfgSupported == true) { "Query DLSS-G state and check dynamic mode support first" }
        } else if (numFramesToGenerate > 1 || state != null) {
            check(state != null && numFramesToGenerate <= state.numFramesToGenerateMax) {
                "Requested DLSS-G multiplier exceeds the last device capability query"
            }
        }
    }

    internal fun write(scope: Arena): MemorySegment {
        val data = scope.allocate(CslDlssGOptions.layout)
        val o = NPointer<CslDlssGOptions>(data.address())
        o.mode = mode.value.toUInt()
        o.numFramesToGenerate = numFramesToGenerate.toUInt()
        o.flags = flags.toUInt()
        o.dynamicResWidth = dynamicResWidth.toUInt()
        o.dynamicResHeight = dynamicResHeight.toUInt()
        o.numBackBuffers = numBackBuffers.toUInt()
        o.mvecDepthWidth = mvecDepthWidth.toUInt()
        o.mvecDepthHeight = mvecDepthHeight.toUInt()
        o.colorWidth = colorWidth.toUInt()
        o.colorHeight = colorHeight.toUInt()
        o.colorBufferFormat = colorBufferFormat.toUInt()
        o.mvecBufferFormat = mvecBufferFormat.toUInt()
        o.depthBufferFormat = depthBufferFormat.toUInt()
        o.hudLessBufferFormat = hudLessBufferFormat.toUInt()
        o.uiBufferFormat = uiBufferFormat.toUInt()
        o.queueParallelismMode = queueParallelismMode.value.toUInt()
        o.enableUserInterfaceRecomposition = enableUserInterfaceRecomposition.flag()
        o.dynamicTargetFrameRate = dynamicTargetFrameRate
        return data
    }
}

/** Frame count and last API error are per query interval. The completion fence is borrowed from the plugin. */
public data class SlDlssGState(
    public val estimatedVramUsageInBytes: ULong,
    public val status: Int,
    public val minWidthOrHeight: Int,
    public val numFramesActuallyPresented: Int,
    public val numFramesToGenerateMax: Int,
    public val isVsyncSupportAvailable: Boolean,
    public val inputsProcessingCompletionFence: MemorySegment,
    public val lastPresentInputsProcessingCompletionFenceValue: ULong,
    public val isDynamicMfgSupported: Boolean,
    public val lastApiError: Int,
)

public fun StreamlineRuntime.setDlssG(options: SlDlssGOptions, viewport: Int = 0): Int {
    checkBound()
    check(frameGeneration) { "Request DLSS-G at startup" }
    require(viewport >= 0)
    options.validate(backend, generationState, reflexActive)
    val code = Arena.ofConfined().use { scope ->
        raw.result("slDLSSGSetOptions", raw.dlssGOptions(session, viewport, options.write(scope)))
    }
    if (code == 0) generationActive = options.mode != SlDlssGMode.OFF
    return code
}

/** Query once per measurement interval on the presenting thread. This consumes the presentation delta. */
public fun StreamlineRuntime.dlssGState(options: SlDlssGOptions? = null, viewport: Int = 0): SlDlssGState {
    checkBound()
    check(frameGeneration) { "Request DLSS-G at startup" }
    require(viewport >= 0)
    return Arena.ofConfined().use { scope ->
        val out = scope.allocate(CslDlssGState.layout)
        raw.checked("slDLSSGGetState", raw.dlssGState(session, viewport, options?.write(scope) ?: MemorySegment.NULL, out))
        val s = NPointer<CslDlssGState>(out.address())
        SlDlssGState(
            s.estimatedVRAMUsageInBytes, s.status.toInt(), s.minWidthOrHeight.toInt(),
            s.numFramesActuallyPresented.toInt(), s.numFramesToGenerateMax.toInt(), s.vsyncSupportAvailable != 0u,
            MemorySegment.ofAddress(s.inputsProcessingCompletionFence._address), s.lastPresentInputsProcessingCompletionFenceValue,
            s.dynamicMFGSupported != 0u, s.lastApiError,
        ).also { generationState = it }
    }
}

public enum class SlDlssPreset(public val value: Int) {
    DEFAULT(0), E(5), F(6), G(7), H(8), I(9), J(10), K(11), L(12), M(13), N(14), O(15),
}

/** Set quality to null for sl::DLSSMode::eOff. */
public data class SlDlssOptions(
    public val quality: DlssQuality?,
    public val outputWidth: Int,
    public val outputHeight: Int,
    public val hdr: Boolean = true,
    public val autoExposure: Boolean = true,
    public val preExposure: Float = 1f,
    public val exposureScale: Float = 1f,
    public val invertIndicatorX: Boolean = false,
    public val invertIndicatorY: Boolean = false,
    public val alphaUpscaling: Boolean = false,
    public val preset: SlDlssPreset = SlDlssPreset.DEFAULT,
) {
    init {
        require(outputWidth > 0 && outputHeight > 0)
        require(preExposure > 0 && preExposure.isFinite() && exposureScale > 0 && exposureScale.isFinite())
    }

    internal fun write(scope: Arena): MemorySegment {
        val data = scope.allocate(CslDlssOptions.layout)
        val o = NPointer<CslDlssOptions>(data.address())
        o.mode = when (quality) {
            null -> 0u
            DlssQuality.PERFORMANCE -> 1u
            DlssQuality.BALANCED -> 2u
            DlssQuality.QUALITY -> 3u
            DlssQuality.ULTRA_PERFORMANCE -> 4u
            DlssQuality.ULTRA_QUALITY -> 5u
            DlssQuality.DLAA -> 6u
        }
        o.outputWidth = outputWidth.toUInt()
        o.outputHeight = outputHeight.toUInt()
        o.preExposure = preExposure
        o.exposureScale = exposureScale
        o.hdr = hdr.flag()
        o.autoExposure = autoExposure.flag()
        o.invertX = invertIndicatorX.flag()
        o.invertY = invertIndicatorY.flag()
        o.alphaUpscaling = alphaUpscaling.flag()
        o.preset = preset.value.toUInt()
        return data
    }
}

public data class SlDlssSettings(
    public val renderWidth: Int,
    public val renderHeight: Int,
    public val minWidth: Int,
    public val minHeight: Int,
    public val maxWidth: Int,
    public val maxHeight: Int,
    @Deprecated("Sharpening is no longer supported") public val sharpness: Float,
)

public fun StreamlineRuntime.setDlss(options: SlDlssOptions, viewport: Int = 0): Int {
    checkBound()
    check(superResolution) { "Request Streamline DLSS at startup" }
    require(viewport >= 0)
    return Arena.ofConfined().use { raw.result("slDLSSSetOptions", raw.dlssOptions(session, viewport, options.write(it))) }
}

public fun StreamlineRuntime.optimalSettings(options: SlDlssOptions): SlDlssSettings {
    checkBound()
    check(superResolution) { "Request Streamline DLSS at startup" }
    require(options.quality != null)
    return Arena.ofConfined().use { scope ->
        val out = scope.allocate(CslDlssSettings.layout)
        raw.checked("slDLSSGetOptimalSettings", raw.dlssOptimal(session, options.write(scope), out))
        val s = NPointer<CslDlssSettings>(out.address())
        check(s.renderWidth > 0u && s.renderHeight > 0u) { "DLSS mode not available at the requested size" }
        SlDlssSettings(s.renderWidth.toInt(), s.renderHeight.toInt(), s.minWidth.toInt(), s.minHeight.toInt(),
            s.maxWidth.toInt(), s.maxHeight.toInt(), s.sharpness)
    }
}

public fun StreamlineRuntime.dlssVramBytes(viewport: Int = 0): ULong {
    checkBound()
    check(superResolution)
    require(viewport >= 0)
    return Arena.ofConfined().use { scope ->
        val out = scope.allocate(JAVA_LONG)
        raw.checked("slDLSSGetState", raw.dlssState(session, viewport, out))
        out.get(JAVA_LONG, 0).toULong()
    }
}

/** Call only after GPU completion. Disable the selected feature first. */
public fun StreamlineRuntime.freeResources(feature: SlFeature, viewport: Int = 0): Int {
    checkBound()
    require(viewport >= 0)
    require(feature == SlFeature.DLSS && superResolution || feature == SlFeature.DLSS_G && frameGeneration)
    check(feature != SlFeature.DLSS_G || !generationActive) { "Disable DLSS-G before releasing its resources" }
    return raw.result("slFreeResources", raw.freeResources(session, viewport, feature.value))
}
