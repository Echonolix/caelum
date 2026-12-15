package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.fsr.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.vulkan.*
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer

internal fun loadGeneration(life: Lifetime, evidence: Evidence): FsrFrameGeneration {
    if (evidence.options.interpolated != 1) throw Unsupported("This FSR swapchain generates one intermediate frame")
    val backend = if (evidence.options.backend == Backend.D3D12) "dx12" else "vk"
    val path = environment("CAELUM_FSR_SDK").resolve("Kits/FidelityFX/signedbin")
    val loader = evidence.binary("fgLoader", path.resolve("amd_fidelityfx_loader_$backend.dll"))
    evidence.binary("frameGeneration", path.resolve("amd_fidelityfx_framegeneration_$backend.dll"))
    return life.own(FsrFrameGeneration.load(loader))
}

internal fun FsrGenerationBackend.recordVersions(evidence: Evidence): FsrVersion {
    evidence.meta("frameGenerationVersions", versions())
    val versions = swapchainVersions()
    evidence.meta("swapchainVersions", versions)
    return versions.firstOrNull() ?: throw Unsupported("No AMD FG swapchain provider")
}

internal class AmdFrames(
    life: Lifetime,
    private val proxy: FsrSwapchain,
    input: Size,
    output: Size,
    format: UInt,
    private val log: Evidence,
) {
    private val generator = life.own(proxy.createFrameGeneration(input.extent(), output.extent(), format))
    private lateinit var depth: FsrResource
    private lateinit var motion: FsrResource
    private lateinit var ui: FsrResource
    private var first = -1
    private var last = -1
    private var wasEnabled = false

    init {
        log.meta("fgProvider", generator.providerVersion)
        // The 3.1.7 Vulkan swapchain does not implement the active-provider query.
        // Its explicit version override is recorded when constructing the swapchain.
        if (proxy is FsrD3D12Swapchain) log.meta("swapchainProvider", proxy.providerVersion)
        life.defer {
            proxy.waitForPresents()
            generator.checkCallbacks()
            val presented = (proxy as? FsrVulkanSwapchain)?.lastPresentCount()
            log.generation?.amd(generator.dispatchCount, generator.generatedFrames, presented)
            log.meta("fg-$first-$last", mapOf(
                "dispatchCount" to generator.dispatchCount, "requested" to generator.generatedFrames,
                "lastDispatchId" to generator.lastDispatchFrameId,
                "replacementPresentCount" to presented,
            ))
        }
    }

    fun bind(images: DirectImages, layers: DirectLayers) {
        depth = generator.image(images.depth.resource)
        motion = generator.image(images.motion.resource)
        ui = generator.image(layers.ui.resource)
    }

    fun bind(images: VulkanImages, layers: VulkanLayers) {
        fun image(v: VulkanImage) = generator.image(v.image, v.format, v.size.extent(), v.usage)
        depth = image(images.depth)
        motion = image(images.motion)
        ui = image(layers.ui)
    }

    private fun params(frame: Frame, tick: Tick): FsrGenerationFrame {
        check(frame.id == tick.id)
        if (first < 0) first = frame.id
        last = frame.id
        val enabled = log.options.featuresEnabled(frame.id)
        tick.reports["enabled"] = enabled
        val reset = frame.reset || enabled && !wasEnabled
        wasEnabled = enabled
        return FsrGenerationFrame(frame.id.toLong(), frame.input.extent(), depth, motion,
            FsrJitter(frame.jitter.x, frame.jitter.y), FsrJitter(1f, 1f), Scene.FRAME_MS,
            Scene.NEAR, Scene.FAR, Scene.FOV, reset = reset, enabled = enabled,
            ui = if (!enabled && proxy is FsrVulkanSwapchain) null else ui,
            uiFlags = 3u, camera = FsrCamera(FsrVec3(frame.cameraAt(frame.id), 1.35f, 0f)))
    }

    fun record(list: Com, frame: Frame, tick: Tick) = generator.prepare(list, params(frame, tick))
    fun record(command: VkCommandBuffer, frame: Frame, tick: Tick) = generator.prepare(command, params(frame, tick))

    fun presented(tick: Tick) {
        generator.checkCallbacks()
        tick.reports["dispatchCount"] = generator.dispatchCount
        tick.reports["requested"] = generator.generatedFrames
        tick.reports["lastDispatchId"] = generator.lastDispatchFrameId
        if (proxy is FsrVulkanSwapchain) tick.reports["replacementPresentCount"] = proxy.lastPresentCount()
    }
}
