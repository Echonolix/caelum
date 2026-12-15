package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.dlss.*
import net.echonolix.caelum.dlss.streamline.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.upscaling.vulkan.*
import net.echonolix.caelum.vulkan.enums.VkImageLayout
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer

internal fun Streamline.superResolutionD3D12(): D3DProvider = D3DProvider { _, config ->
    val size = configureSr(config)
    object : D3DEffect {
        override val input = size
        override val label = "SL DLSS SR"
        override fun bind(textures: DirectImages): DirectDispatch {
            val gbufferLife = if (api.frameGeneration) SlLifecycle.UNTIL_PRESENT else SlLifecycle.UNTIL_EVALUATE
            val tags = listOf(
                textures.color.tag(SlBuffer.SCALING_INPUT_COLOR, SlLifecycle.UNTIL_EVALUATE),
                textures.output.tag(SlBuffer.SCALING_OUTPUT_COLOR, SlLifecycle.UNTIL_EVALUATE, DX_UAV),
                textures.motion.tag(SlBuffer.MOTION_VECTORS, gbufferLife),
                textures.depth.tag(SlBuffer.DEPTH, gbufferLife),
            )
            return DirectDispatch { _, list, scene ->
                constants(scene)
                frame.tag(list, tags).slCheck("DLSS inputs")
                frame.evaluateDlss(list).slCheck("DLSS evaluate").toString()
            }
        }
    }
}

internal fun Streamline.superResolutionVulkan(): VulkanProvider = VulkanProvider { _, config ->
    val size = configureSr(config)
    object : VulkanEffect {
        override val input = size
        override val label = "SL DLSS SR"
        override fun bind(textures: VulkanImages): VulkanDispatch {
            val gbufferLife = if (api.frameGeneration) SlLifecycle.UNTIL_PRESENT else SlLifecycle.UNTIL_EVALUATE
            val tags = listOf(
                textures.color.tag(SlBuffer.SCALING_INPUT_COLOR, SlLifecycle.UNTIL_EVALUATE),
                textures.output.tag(SlBuffer.SCALING_OUTPUT_COLOR, SlLifecycle.UNTIL_EVALUATE, VkImageLayout.GENERAL),
                textures.motion.tag(SlBuffer.MOTION_VECTORS, gbufferLife),
                textures.depth.tag(SlBuffer.DEPTH, gbufferLife),
            )
            return VulkanDispatch { _, command, scene ->
                constants(scene)
                frame.tag(command, tags).slCheck("DLSS inputs")
                frame.evaluateDlss(command).slCheck("DLSS evaluate").toString()
            }
        }
    }
}

internal fun Texture.tag(type: SlBuffer, life: SlLifecycle, state: Int = DX_READ) =
    SlD3D12Tag(type, resource, state, size.width, size.height, life)

internal fun VulkanImage.tag(
    type: SlBuffer, life: SlLifecycle, layout: VkImageLayout = VkImageLayout.SHADER_READ_ONLY_OPTIMAL,
) = SlVulkanTag(type, DlssVulkanImage(image, view, format, size.width, size.height, aspect.value),
    checkNotNull(memory), layout, usage, life)

internal class NvidiaFrames(private val sl: Streamline) {
    private val life = SlLifecycle.UNTIL_PRESENT

    fun d3d12(images: DirectImages, layers: DirectLayers): (Frame, Com) -> Unit {
        val tags = buildList {
            // Shared G-buffer tags used by SR already remain valid through present.
            if (!sl.api.superResolution) {
                add(images.depth.tag(SlBuffer.DEPTH, life))
                add(images.motion.tag(SlBuffer.MOTION_VECTORS, life))
            }
            add(layers.scene.tag(SlBuffer.HUD_LESS_COLOR, life))
            add(layers.ui.tag(SlBuffer.UI_COLOR_AND_ALPHA, life))
        }
        return { scene, list ->
            if (sl.generating) {
                sl.constants(scene)
                sl.frame.tag(list, tags).slCheck("D3D12 DLSS-G inputs")
            }
        }
    }

    fun vulkan(images: VulkanImages, layers: VulkanLayers): (Frame, VkCommandBuffer) -> Unit {
        val tags = buildList {
            // Shared G-buffer tags used by SR already remain valid through present.
            if (!sl.api.superResolution) {
                add(images.depth.tag(SlBuffer.DEPTH, life))
                add(images.motion.tag(SlBuffer.MOTION_VECTORS, life))
            }
            add(layers.scene.tag(SlBuffer.HUD_LESS_COLOR, life))
            add(layers.ui.tag(SlBuffer.UI_COLOR_AND_ALPHA, life))
        }
        return { scene, command ->
            if (sl.generating) {
                sl.constants(scene)
                sl.frame.tag(command, tags).slCheck("Vulkan DLSS-G inputs")
            }
        }
    }
}
