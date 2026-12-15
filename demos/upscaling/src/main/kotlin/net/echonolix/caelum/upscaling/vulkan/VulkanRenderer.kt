package net.echonolix.caelum.upscaling.vulkan

import net.echonolix.caelum.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.vulkan.*
import net.echonolix.caelum.vulkan.enums.*
import net.echonolix.caelum.vulkan.flags.*
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.*
import net.echonolix.caelum.upscaling.providers.*
import net.echonolix.caelum.fsr.FsrResources
import java.lang.foreign.Arena

internal fun interface VulkanProvider {
    fun configure(life: Lifetime, config: Configuration): VulkanEffect
}

internal fun interface VulkanDispatch {
    fun record(arena: Arena, command: VkCommandBuffer, frame: Frame): String
}

internal interface VulkanEffect {
    val input: Size
    val label: String
    fun sample(frame: Int, output: Size): Jitter = Scene.halton(frame, input, output)
    fun bind(textures: VulkanImages): VulkanDispatch
}

internal class VulkanRenderer(life: Lifetime, options: Options, evidence: Evidence) : Renderer {
    private val vk = VulkanDevice(life, options, evidence)
    override val timeline = Timeline(when (options.latency) {
        Latency.OFF -> null
        Latency.ANTILAG -> antiLag(life, vk)
        Latency.REFLEX -> checkNotNull(vk.sl)
        else -> throw Unsupported("Unsupported Vulkan latency mode ${options.latency}")
    })
    private val commands = Commands(life, vk)
    private val provider: VulkanProvider? = when (options.mode) {
        Mode.NATIVE, Mode.BILINEAR -> null
        Mode.XESS -> intelVulkan(vk)
        Mode.FSR -> amdVulkan(life, vk)
        Mode.DLSS -> vk.sl?.superResolutionVulkan() ?: nvidiaVulkan(life, vk, commands)
    }
    private val generation = if (options.generation == Generation.FSR) {
        loadGeneration(life, evidence).vulkan(vk.device, vk.gdpa)
    } else null
    private var size = options.initial

    init {
        life.defer { commands.drain() }
    }

    override val hwnd get() = vk.window.nativeWindow()
    override fun pollClose(): Boolean = vk.window.closeRequested()
    override fun selectedView(): View = vk.window.selectedView()

    override fun configure(life: Lifetime, config: Configuration): Pass {
        if (size != config.output) {
            vk.window.resize(config.output)
            size = config.output
        }
        val chain = Swapchain(life, vk, config.output, generation)
        val effect = provider?.configure(life, config)
        val mode = vk.options.mode
        val input = effect?.input ?: config.controlInput(mode, vk.options.controlSize)
        vk.window.title("Caelum · Vulkan · ${vk.name} · ${effect?.label ?: mode}${if (vk.options.ray == RayMode.OFF) "" else " + ${vk.options.ray}"} · ${config.quality} · $input → $size")
        return VulkanPass(life, vk, chain, commands, input, effect).also {
            life.defer {
                commands.drain(chain.proxy)
                vk.sl?.endPass()
            }
        }
    }
}

private class VulkanPass(
    life: Lifetime,
    private val vk: VulkanDevice,
    private val chain: Swapchain,
    private val commands: Commands,
    override val input: Size,
    private val effect: VulkanEffect?,
) : Pass {
    private val images = VulkanImages(life, vk, input, chain.size)
    private val layers = if (vk.options.separateUi) VulkanLayers(life, vk, chain) else null
    private val proxyComposites = vk.options.generation == Generation.FSR
    private val nvidia = if (vk.options.generation == Generation.DLSS) {
        NvidiaFrames(checkNotNull(vk.sl)).vulkan(images, checkNotNull(layers))
    } else null
    private val amd = chain.proxy?.let {
        AmdFrames(life, it, input, chain.size, FsrResources.surfaceFormatVK(chain.format.value), vk.evidence)
            .apply { bind(images, checkNotNull(layers)) }
    }
    private val pipelines = VulkanPipelines(life, vk.device, images, chain)
    private val rays = if (images.rays != null) VulkanRays(life, vk, images) else null
    private val dispatch = effect?.bind(images)
    private val additional = listOfNotNull(images.mask) + images.rays?.bindings.orEmpty()
    private val readbacks = List(IN_FLIGHT) {
        if (vk.options.capture) (images.targets + chain.images + additional).associateWith { VulkanReadback(life, vk, it) }
        else emptyMap()
    }

    override fun sample(frame: Int): Jitter = effect?.sample(frame, chain.size) ?: Jitter(0f, 0f)

    override fun draw(frame: Frame, tick: Tick): Pending = Arena.ofConfined().use { arena ->
        val copies = readbacks[tick.slot]
        val index = chain.acquire(arena, tick.slot)
        val back = chain.images[index]
        back.discardAcquired()
        commands.begin(arena, tick)
        val command = commands.command
        val scene = if (rays != null) {
            rays.record(arena, command, frame, tick.slot)
            "Vulkan RayQuery"
        } else {
            images.color.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
            images.motion.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL, force = true)
            images.depth.transition(arena, command, VkImageLayout.DEPTH_STENCIL_ATTACHMENT_OPTIMAL, force = true)
            if (images.opaque != null) {
                images.opaque.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
                pipelines.draw(arena, command, frame.copy(reactive = false), images.opaque)
                images.opaque.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
                images.motion.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL, force = true)
                images.depth.transition(arena, command, VkImageLayout.DEPTH_STENCIL_ATTACHMENT_OPTIMAL, force = true)
            }
            images.materialMask?.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
            pipelines.draw(arena, command, frame, images.color)
            images.materialMask?.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            "control"
        }
        val result = if (dispatch == null) scene else {
            images.exposure.clear(arena, command, 1f)
            if (frame.capture) images.output.clear(arena, command, Scene.SENTINEL)
            images.color.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.motion.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.depth.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.exposure.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.output.transition(arena, command, VkImageLayout.GENERAL)
            rays?.beforeEvaluate(command)
            val result = dispatch.record(arena, command, frame)
            if (rays != null) "$scene + $result" else result
        }
        val output = if (effect == null) images.color else images.output
        if (frame.capture) {
            for (image in additional) copies.getValue(image).recordCopy(arena, command)
            for (image in images.targets) {
                if (effect != null || image !== images.output) copies.getValue(image).recordCopy(arena, command)
            }
        }
        val source = when (frame.view) {
            View.OUTPUT -> output
            View.COLOR -> images.color
            View.MOTION -> images.motion
            View.DEPTH -> images.depth
        }
        source.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
        if (layers != null) {
            layers.scene.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
            pipelines.draw(arena, command, frame, layers.scene, source)
            layers.ui.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
            pipelines.draw(arena, command, frame, layers.ui, source, 1)
            layers.scene.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            layers.ui.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.depth.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
            images.motion.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
        }
        back.transition(arena, command, VkImageLayout.COLOR_ATTACHMENT_OPTIMAL)
        val compositing = proxyComposites && vk.options.featuresEnabled(frame.id)
        pipelines.draw(arena, command, frame, back, source, if (layers != null && !compositing) 2 else 0)
        if (frame.capture) copies.getValue(back).recordCopy(arena, command)
        // Both vendors render to proxy textures. FFX samples the texture,
        // Streamline copies it, and only the ordinary path presents it directly.
        val layout = when (vk.options.generation) {
            Generation.FSR -> VkImageLayout.SHADER_READ_ONLY_OPTIMAL
            Generation.DLSS -> VkImageLayout.TRANSFER_SRC_OPTIMAL
            else -> VkImageLayout.PRESENT_SRC_KHR
        }
        back.transition(arena, command, layout)
        nvidia?.invoke(frame, command)
        amd?.record(command, frame, tick)
        val (fence, present) = commands.submit(arena, tick, chain, index)
        amd?.presented(tick)
        Pending(frame, tick) {
            Arena.ofConfined().use { scope ->
                val duration = commands.collect(scope, tick, fence)
                fun read(image: VulkanImage): Image = copies.getValue(image).read(scope)
                val capture = if (frame.capture) Capture(
                    read(images.color), read(images.motion), read(images.depth),
                    if (effect == null) null else read(output), read(back), images.mask?.let { read(it) },
                    images.rays?.map(::read),
                ) else null
                Submission(result, fence, present, output.image.nativeValue, source.image.nativeValue, capture, duration)
            }
        }
    }
}
