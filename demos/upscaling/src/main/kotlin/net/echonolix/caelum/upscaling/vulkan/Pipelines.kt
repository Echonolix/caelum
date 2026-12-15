@file:OptIn(net.echonolix.caelum.UnsafeAPI::class)

package net.echonolix.caelum.upscaling.vulkan

import net.echonolix.caelum.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.vulkan.*
import net.echonolix.caelum.vulkan.enums.*
import net.echonolix.caelum.vulkan.flags.*
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*

internal class VulkanPipelines(
    private val life: Lifetime,
    private val device: VkDevice,
    private val images: VulkanImages,
    private val swapchain: Swapchain,
) {
    private val layout: VkPipelineLayout
    private val scene: VkPipeline?
    private val sceneShader = if (images.materialMask != null) "SceneMaskPS" else "ScenePS"
    private val sceneFormats = listOfNotNull(images.color, images.motion, images.materialMask).map { it.format.value }.toIntArray()
    private val display: VkPipeline
    private val sets: Map<VulkanImage, VkDescriptorSet>

    init {
        val arena = life.arena
        val binding = arena.struct(VkDescriptorSetLayoutBinding) {
            descriptorType = VkDescriptorType.SAMPLED_IMAGE
            descriptorCount = 1u
            stageFlags = VkShaderStageFlags.FRAGMENT
        }
        val descriptorInfo = arena.struct(VkDescriptorSetLayoutCreateInfo) {
            bindingCount = 1u
            pBindings = binding.ptr()
        }
        val descriptors = device.createDescriptorSetLayout(descriptorInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyDescriptorSetLayout(descriptors, null) }
        val range = arena.struct(VkPushConstantRange) {
            stageFlags = VkShaderStageFlags.FRAGMENT
            size = Scene.CONSTANT_BYTES.toUInt()
        }
        val layoutInfo = arena.struct(VkPipelineLayoutCreateInfo) {
            setLayoutCount = 1u
            pSetLayouts = arena.handle(descriptors)
            pushConstantRangeCount = 1u
            pPushConstantRanges = range.ptr()
        }
        layout = device.createPipelineLayout(layoutInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyPipelineLayout(layout, null) }
        val poolSize = arena.struct(VkDescriptorPoolSize) {
            type = VkDescriptorType.SAMPLED_IMAGE
            descriptorCount = images.targets.size.toUInt()
        }
        val poolInfo = arena.struct(VkDescriptorPoolCreateInfo) {
            maxSets = poolSize.descriptorCount
            poolSizeCount = 1u
            pPoolSizes = poolSize.ptr()
        }
        val pool = device.createDescriptorPool(poolInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyDescriptorPool(pool, null) }
        val allocate = arena.struct(VkDescriptorSetAllocateInfo) {
            descriptorPool = pool
            descriptorSetCount = 1u
            pSetLayouts = arena.handle(descriptors)
        }
        sets = images.targets.associateWith { texture ->
            val slot = arena.allocate(JAVA_LONG)
            device.allocateDescriptorSets(allocate.ptr(), slot.pointer<VkDescriptorSetHandle>()).getOrThrow()
            val set = VkDescriptorSet.fromNativeData(pool, slot.get(JAVA_LONG, 0))
            val info = arena.struct(VkDescriptorImageInfo) {
                imageView = texture.view
                imageLayout = VkImageLayout.SHADER_READ_ONLY_OPTIMAL
            }
            val write = arena.struct(VkWriteDescriptorSet) {
                dstSet = set
                descriptorCount = 1u
                descriptorType = VkDescriptorType.SAMPLED_IMAGE
                pImageInfo = info.ptr()
            }
            device.updateDescriptorSets(1u, write.ptr(), 0u, nullptr())
            set
        }
        scene = if (images.rays == null) pipeline(true) else null
        display = pipeline(false)
    }

    private fun pipeline(isScene: Boolean): VkPipeline = Lifetime().use { temp ->
        val arena = temp.arena
        val target = if (isScene) images.color.size else swapchain.size
        val stages = arena.array(VkPipelineShaderStageCreateInfo, 2)
        for (i in 0..1) {
            val entry = if (i == 0) "SceneVS" else if (isScene) sceneShader else "DisplayPS"
            val bytes = arena.shader("$entry.spv")
            val info = arena.struct(VkShaderModuleCreateInfo) {
                codeSize = bytes.byteSize()
                pCode = bytes.pointer()
            }
            val shader = device.createShaderModule(info.ptr(), null).getOrThrow()
            temp.defer { device.destroyShaderModule(shader, null) }
            stages[i.toLong()].apply {
                stage = if (i == 0) VkShaderStageFlags.VERTEX else VkShaderStageFlags.FRAGMENT
                module = shader
                pName = arena.text(entry)
            }
        }
        val viewport = arena.struct(VkViewport) {
            width = target.width.toFloat()
            height = target.height.toFloat()
            maxDepth = 1f
        }
        val scissor = arena.struct(VkRect2D) {
            extent.width = target.width.toUInt()
            extent.height = target.height.toUInt()
        }
        val formats = if (isScene) sceneFormats
            else intArrayOf(swapchain.format.value)
        val attachments = arena.array(VkPipelineColorBlendAttachmentState, formats.size)
        for (i in formats.indices) attachments[i.toLong()].colorWriteMask = VkColorComponentFlags(15)
        val info = arena.struct(VkGraphicsPipelineCreateInfo) {
            pNext = arena.struct(VkPipelineRenderingCreateInfo) {
                colorAttachmentCount = formats.size.toUInt()
                pColorAttachmentFormats = arena.indexes(*formats).pointer()
                if (isScene) depthAttachmentFormat = images.depth.format
            }.ptr()
            stageCount = 2u
            pStages = stages.ptr()
            pVertexInputState = arena.struct(VkPipelineVertexInputStateCreateInfo).ptr()
            pInputAssemblyState = arena.struct(VkPipelineInputAssemblyStateCreateInfo) {
                topology = VkPrimitiveTopology.TRIANGLE_LIST
            }.ptr()
            pViewportState = arena.struct(VkPipelineViewportStateCreateInfo) {
                viewportCount = 1u
                pViewports = viewport.ptr()
                scissorCount = 1u
                pScissors = scissor.ptr()
            }.ptr()
            pRasterizationState = arena.struct(VkPipelineRasterizationStateCreateInfo) {
                polygonMode = VkPolygonMode.FILL
                cullMode = VkCullModeFlags(0)
                frontFace = VkFrontFace.COUNTER_CLOCKWISE
                lineWidth = 1f
            }.ptr()
            pMultisampleState = arena.struct(VkPipelineMultisampleStateCreateInfo) {
                rasterizationSamples = VkSampleCountFlags.`1_BIT`
            }.ptr()
            pDepthStencilState = arena.struct(VkPipelineDepthStencilStateCreateInfo) {
                if (isScene) {
                    depthTestEnable = 1u
                    depthWriteEnable = 1u
                    depthCompareOp = VkCompareOp.ALWAYS
                }
            }.ptr()
            pColorBlendState = arena.struct(VkPipelineColorBlendStateCreateInfo) {
                attachmentCount = formats.size.toUInt()
                pAttachments = attachments.ptr()
            }.ptr()
            layout = this@VulkanPipelines.layout
            basePipelineIndex = -1
        }
        val pipeline = device.createGraphicsPipelines(null, 1u, info.ptr(), null).getOrThrow()
        life.defer { device.destroyPipeline(pipeline, null) }
        pipeline
    }

    fun draw(
        arena: Arena, command: VkCommandBuffer, frame: Frame, target: VulkanImage, source: VulkanImage? = null,
        layer: Int = 0,
    ) {
        val scenePass = source == null
        val count = if (scenePass) sceneFormats.size else 1
        val colors = arena.array(VkRenderingAttachmentInfo, count)
        for (i in 0 until count) {
            colors[i.toLong()].apply {
                imageView = when (i) {
                    0 -> target.view
                    1 -> images.motion.view
                    else -> checkNotNull(images.materialMask).view
                }
                imageLayout = VkImageLayout.COLOR_ATTACHMENT_OPTIMAL
                loadOp = VkAttachmentLoadOp.DONT_CARE
                storeOp = VkAttachmentStoreOp.STORE
            }
        }
        val render = arena.struct(VkRenderingInfo) {
            renderArea.extent.width = target.size.width.toUInt()
            renderArea.extent.height = target.size.height.toUInt()
            layerCount = 1u
            colorAttachmentCount = count.toUInt()
            pColorAttachments = colors.ptr()
            if (scenePass) pDepthAttachment = arena.struct(VkRenderingAttachmentInfo) {
                imageView = images.depth.view
                imageLayout = VkImageLayout.DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                loadOp = VkAttachmentLoadOp.DONT_CARE
                storeOp = VkAttachmentStoreOp.STORE
            }.ptr()
        }
        val data = frame.constants(source == images.output, layer)
        val constants = arena.allocate(Scene.CONSTANT_BYTES.toLong(), 4)
        MemorySegment.copy(data, 0, constants, JAVA_FLOAT, 0, data.size)
        command.cmdBeginRendering(render.ptr())
        command.cmdBindPipeline(VkPipelineBindPoint.GRAPHICS, if (scenePass) checkNotNull(scene) else display)
        command.cmdPushConstants(layout, VkShaderStageFlags.FRAGMENT, 0u, Scene.CONSTANT_BYTES.toUInt(), constants.pointer<NFloat>())
        if (source != null) {
            command.cmdBindDescriptorSets(VkPipelineBindPoint.GRAPHICS, layout, 0u, 1u, arena.handle(sets.getValue(source)), 0u, nullptr())
        }
        command.cmdDraw(3u, 1u, 0u, 0u)
        command.cmdEndRendering()
    }
}
