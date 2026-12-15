package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.dlss.streamline.*
import net.echonolix.caelum.dlss.DlssQuality
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.vulkan.handles.VkPhysicalDevice
import java.nio.file.Path
import java.util.UUID

internal fun Int.slCheck(operation: String): Int {
    if (this != SlCode.OK.value) throw StreamlineException(operation, this, "demo")
    return this
}

/** One owner, established before the first graphics API call. No second NGX session. */
internal class Streamline(life: Lifetime, private val evidence: Evidence) : FrameEvents {
    private val options = evidence.options
    private val features = buildList {
        add(SlFeature.REFLEX)
        add(SlFeature.PCL)
        if (options.generation == Generation.DLSS) add(SlFeature.DLSS_G)
        if (options.mode == Mode.DLSS) add(SlFeature.DLSS)
    }
    val api: StreamlineRuntime
    val requirements: List<SlRequirements>
    lateinit var frame: SlFrame
        private set
    private var active: Boolean? = null
    private var stopped = false
    private var srOptions: SlDlssOptions? = null
    private var constantsId = -1
    private var caps: SlDlssGState? = null
    private var generationSet = false
    var generating = false
        private set

    init {
        val bridge = System.getenv("CAELUM_STREAMLINE_BRIDGE")?.let(Path::of)
            ?: Path.of("dlss/build/native/windows-x86_64/caelum_dlss_sl.dll")
        val sdk = environment("CAELUM_STREAMLINE_SDK")
        api = life.own(StreamlineRuntime.load(
            evidence.binary("slBridge", bridge), sdk, evidence.directory.resolve("streamline"),
            SlBackend.valueOf(options.backend.name), UUID.fromString("26c8f002-667e-411d-b1dc-b764ca86a333"),
            "Caelum-1.0", SlFeature.DLSS_G in features, SlFeature.DLSS in features,
        ))
        val production = sdk.resolve("bin/x64")
        evidence.binary("interposer", production.resolve("sl.interposer.dll"))
        if (api.frameGeneration) evidence.binary("slGeneration", production.resolve("nvngx_dlssg.dll"))
        if (api.superResolution) evidence.binary("slSR", production.resolve("nvngx_dlss.dll"))
        requirements = features.map { feature ->
            val result = api.requirements(feature)
            evidence.meta("requirements-$feature", result)
            result
        }
    }

    fun probe(adapter: Com, bound: Boolean) = probe(bound) { api.support(it, adapter) }
    fun probe(gpu: VkPhysicalDevice, bound: Boolean) = probe(bound) { api.support(it, gpu) }

    private fun probe(bound: Boolean, query: (SlFeature) -> SlSupport) {
        for (feature in features) {
            val support = query(feature)
            evidence.meta("support-$feature-bound-$bound", support)
            if (!support.supported && (bound || support.code != SlCode.DEVICE_NOT_CREATED)) {
                throw Unsupported("Streamline $feature ${support.code} (${support.result})")
            }
            if (bound) {
                if (!api.isLoaded(feature)) throw Unsupported("Streamline $feature plugin is unavailable")
                evidence.meta("version-$feature", api.featureVersion(feature))
            }
        }
        if (!bound) return
        evidence.meta("pclInit", api.setPcl().slCheck("slPCLSetOptions"))
        evidence.meta("pcl", api.pclState())
        val state = api.reflexState()
        evidence.meta("reflex", state)
        if (!state.lowLatencyAvailable) throw Unsupported("Reflex low latency is unavailable on this device")
    }

    fun configureSr(config: Configuration): Size {
        val out = config.output
        val settings = SlDlssOptions(DlssQuality.valueOf(config.quality.name), out.width, out.height)
        val size = api.optimalSettings(settings)
        evidence.meta("slOptimal-$out-${config.quality}", size)
        api.setDlss(settings).slCheck("slDLSSSetOptions")
        srOptions = settings
        evidence.meta("providerVersion", api.featureVersion(SlFeature.DLSS))
        return Size(size.renderWidth, size.renderHeight)
    }

    fun constants(scene: Frame) {
        check(scene.id == frame.frameId)
        if (scene.id == constantsId) return
        val camera = Camera(scene)
        val data = SlConstants(camera.projection, camera.inverseProjection, camera.clipToPrevious, camera.previousToClip,
            scene.jitter.x, scene.jitter.y, 1f / scene.input.width, 1f / scene.input.height, Scene.NEAR, Scene.FAR,
            Scene.FOV, scene.input.width.toFloat() / scene.input.height, scene.reset,
            cameraPos = floatArrayOf(scene.cameraAt(scene.id), 1.35f, 0f))
        frame.constants(data).slCheck("slSetConstants")
        constantsId = scene.id
    }

    private fun generation(enabled: Boolean) {
        if (!api.frameGeneration || generationSet && generating == enabled) return
        if (!enabled) {
            api.setDlssG(SlDlssGOptions(SlDlssGMode.OFF)).slCheck("Disable DLSS-G")
        } else {
            val limits = caps ?: api.dlssGState().also {
                caps = it
                evidence.meta("dlssGLimits", it)
            }
            if (options.dynamicTarget > 0 && !limits.isDynamicMfgSupported) throw Unsupported("Dynamic DLSS-G unavailable")
            if (options.interpolated > limits.numFramesToGenerateMax) {
                throw Unsupported("DLSS-G supports at most ${limits.numFramesToGenerateMax} intermediate frames")
            }
            val mode = if (options.dynamicTarget > 0) SlDlssGMode.DYNAMIC else SlDlssGMode.ON
            val cfg = SlDlssGOptions(mode, options.interpolated, flags = SlDlssGFlags.ENABLE_FULLSCREEN_MENU_DETECTION,
                enableUserInterfaceRecomposition = true, dynamicTargetFrameRate = options.dynamicTarget.toFloat())
            api.setDlssG(cfg).slCheck("Enable DLSS-G")
        }
        generating = enabled
        generationSet = true
    }

    /** Called after all application submissions, before releasing a single tagged resource. */
    fun endPass() {
        if (generationSet) generation(false)
        if (constantsId >= 0 && this::frame.isInitialized) {
            frame.clearTags().slCheck("Clear Streamline tags")
            constantsId = -1
        }
        if (generationSet) {
            api.freeResources(SlFeature.DLSS_G).slCheck("Free DLSS-G")
            generationSet = false
        }
        srOptions?.let {
            api.setDlss(it.copy(quality = null)).slCheck("Disable DLSS")
            api.freeResources(SlFeature.DLSS).slCheck("Free DLSS")
            srOptions = null
        }
        if (this::frame.isInitialized) frame.finish()
    }

    fun shutdown() {
        if (stopped) return
        stopped = true
        try {
            if (active != null) {
                if (generating) generation(false)
                val state = api.reflexState(includeReports = true)
                evidence.meta("reflexState", state)
                evidence.meta("reflexOff", api.setReflex(SlReflexMode.OFF).slCheck("Disable Reflex"))
            }
        } finally {
            evidence.meta("slShutdown", api.shutdown().slCheck("slShutdown"))
        }
    }

    override fun mark(tick: Tick, stage: Stage) {
        val enabled = options.featuresEnabled(tick.id)
        if (stage == Stage.SLEEP) {
            if (generating && !enabled) {
                generation(false)
                if (this::frame.isInitialized) frame.clearTags().slCheck("Clear DLSS-G tags")
            }
            if (active != enabled) {
                val mode = if (enabled) SlReflexMode.LOW_LATENCY else SlReflexMode.OFF
                tick.reports["reflexMode"] = api.setReflex(mode, if (enabled) options.minimumIntervalUs else 0).slCheck("slReflexSetOptions")
                active = enabled
            }
            generation(enabled)
            frame = api.beginFrame(tick.id)
            tick.reports["reflex"] = enabled
            tick.reports["sleep"] = frame.sleep().slCheck("slReflexSleep")
            return
        }
        // VK_NV_low_latency2 has no controller input marker. The CPU timestamp
        // is still recorded, alongside all six paired PCL markers.
        if (stage == Stage.INPUT_SAMPLE && options.backend == Backend.VULKAN) {
            tick.reports["INPUT_SAMPLE"] = "CPU"
            return
        }
        val marker = when (stage) {
            Stage.INPUT_SAMPLE -> SlMarker.CONTROLLER_INPUT_SAMPLE
            Stage.SUBMIT_START -> SlMarker.RENDER_SUBMIT_START
            Stage.SUBMIT_END -> SlMarker.RENDER_SUBMIT_END
            else -> SlMarker.valueOf(stage.name)
        }
        tick.reports[stage.name] = frame.marker(marker).slCheck("slPCLSetMarker($marker)")
        if (stage == Stage.PRESENT_END && api.frameGeneration) {
            val state = api.dlssGState()
            tick.reports["enabled"] = generating
            tick.reports["dlssGStatus"] = state.status
            tick.reports["apiError"] = state.lastApiError
            tick.reports["presented"] = state.numFramesActuallyPresented
            check(state.lastApiError == 0) { "DLSS-G asynchronous present failure ${state.lastApiError}" }
            check(!generating || state.status == 0) { "DLSS-G status ${state.status} on frame ${tick.id}" }
        }
    }
}
