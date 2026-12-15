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

internal class VulkanRays(private val life: Lifetime, vk: VulkanDevice, images: VulkanImages) {
    private val world = VulkanWorld(life, vk)
    private val device = vk.device
    private val samples = vk.options.referenceSamples
    private val layers = checkNotNull(images.rays)
    private val targets = listOf(images.color, images.motion, images.depth) + layers.bindings
    private val layout: VkPipelineLayout
    private val set: VkDescriptorSet
    // NGX fills private buffers on consecutive Evaluate calls. Image-specific barriers
    // cannot order those transfers, so include a global dependency at that boundary.
    private val evaluation = life.arena.struct(VkMemoryBarrier) {
        srcAccessMask = VkAccessFlags.MEMORY_WRITE
        dstAccessMask = VkAccessFlags.MEMORY_READ + VkAccessFlags.MEMORY_WRITE
    }
    private val rays: VkPipeline
    private val reference: VkPipeline?

    init {
        val arena = life.arena
        val count = targets.size + 1
        val bindings = arena.array(VkDescriptorSetLayoutBinding, count)
        for (i in 0 until count) bindings[i.toLong()].apply {
            binding = i.toUInt()
            descriptorType = if (i == 0) VkDescriptorType.ACCELERATION_STRUCTURE_KHR else VkDescriptorType.STORAGE_IMAGE
            descriptorCount = 1u
            stageFlags = VkShaderStageFlags.COMPUTE
        }
        val descriptorInfo = arena.struct(VkDescriptorSetLayoutCreateInfo) {
            bindingCount = count.toUInt()
            pBindings = bindings.ptr()
        }
        val descriptors = device.createDescriptorSetLayout(descriptorInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyDescriptorSetLayout(descriptors, null) }
        val range = arena.struct(VkPushConstantRange) {
            stageFlags = VkShaderStageFlags.COMPUTE
            size = RayScene.CONSTANT_BYTES.toUInt()
        }
        val layoutInfo = arena.struct(VkPipelineLayoutCreateInfo) {
            setLayoutCount = 1u
            pSetLayouts = arena.handle(descriptors)
            pushConstantRangeCount = 1u
            pPushConstantRanges = range.ptr()
        }
        layout = device.createPipelineLayout(layoutInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyPipelineLayout(layout, null) }
        val sizes = arena.array(VkDescriptorPoolSize, 2)
        sizes[0L].apply {
            type = VkDescriptorType.ACCELERATION_STRUCTURE_KHR
            descriptorCount = 1u
        }
        sizes[1L].apply {
            type = VkDescriptorType.STORAGE_IMAGE
            descriptorCount = targets.size.toUInt()
        }
        val poolInfo = arena.struct(VkDescriptorPoolCreateInfo) {
            maxSets = 1u
            poolSizeCount = 2u
            pPoolSizes = sizes.ptr()
        }
        val pool = device.createDescriptorPool(poolInfo.ptr(), null).getOrThrow()
        life.defer { device.destroyDescriptorPool(pool, null) }
        val allocate = arena.struct(VkDescriptorSetAllocateInfo) {
            descriptorPool = pool
            descriptorSetCount = 1u
            pSetLayouts = arena.handle(descriptors)
        }
        val slot = arena.allocate(JAVA_LONG)
        device.allocateDescriptorSets(allocate.ptr(), slot.pointer<VkDescriptorSetHandle>()).getOrThrow()
        set = VkDescriptorSet.fromNativeData(pool, slot.get(JAVA_LONG, 0))
        val writes = arena.array(VkWriteDescriptorSet, count)
        for (i in 0 until count) writes[i.toLong()].apply {
            dstSet = set
            dstBinding = i.toUInt()
            descriptorCount = 1u
            descriptorType = bindings[i.toLong()].descriptorType
            if (i == 0) {
                pNext = arena.struct(VkWriteDescriptorSetAccelerationStructureKHR) {
                    accelerationStructureCount = 1u
                    pAccelerationStructures = arena.handle(world.handle)
                }.ptr()
            } else {
                pImageInfo = arena.struct(VkDescriptorImageInfo) {
                    imageView = targets[i - 1].view
                    imageLayout = VkImageLayout.GENERAL
                }.ptr()
            }
        }
        device.updateDescriptorSets(count.toUInt(), writes.ptr(), 0u, nullptr())
        rays = pipeline("RayCS")
        reference = if (vk.options.capture) pipeline("ReferenceCS") else null
    }

    private fun pipeline(entry: String): VkPipeline = Lifetime().use { temp ->
        val arena = temp.arena
        val bytes = arena.shader("$entry.spv")
        val info = arena.struct(VkShaderModuleCreateInfo) {
            codeSize = bytes.byteSize()
            pCode = bytes.pointer()
        }
        val shader = device.createShaderModule(info.ptr(), null).getOrThrow()
        temp.defer { device.destroyShaderModule(shader, null) }
        val config = arena.struct(VkComputePipelineCreateInfo) {
            stage = arena.struct(VkPipelineShaderStageCreateInfo) {
                stage = VkShaderStageFlags.COMPUTE
                module = shader
                pName = arena.text(entry)
            }.ptr()
            layout = this@VulkanRays.layout
        }
        val pipeline = device.createComputePipelines(null, 1u, config.ptr(), null).getOrThrow()
        life.defer { device.destroyPipeline(pipeline, null) }
        pipeline
    }

    fun beforeEvaluate(command: VkCommandBuffer) {
        command.cmdPipelineBarrier(VkPipelineStageFlags.ALL_COMMANDS, VkPipelineStageFlags.ALL_COMMANDS,
            VkDependencyFlags(0), 1u, evaluation.ptr(), 0u, nullptr(), 0u, nullptr())
    }

    fun record(arena: Arena, command: VkCommandBuffer, frame: Frame, slot: Int) {
        world.build(arena, command, frame, slot)
        for (target in targets) target.transition(arena, command, VkImageLayout.GENERAL)
        val constants = RayScene.constants(frame, samples)
        val buffer = arena.allocate(RayScene.CONSTANT_BYTES.toLong(), 4)
        MemorySegment.copy(constants, 0, buffer, JAVA_FLOAT, 0, constants.size)
        command.cmdBindDescriptorSets(VkPipelineBindPoint.COMPUTE, layout, 0u, 1u, arena.handle(set), 0u, nullptr())
        command.cmdPushConstants(layout, VkShaderStageFlags.COMPUTE, 0u, RayScene.CONSTANT_BYTES.toUInt(), buffer.pointer<NFloat>())
        fun dispatch(pipeline: VkPipeline, size: Size) {
            command.cmdBindPipeline(VkPipelineBindPoint.COMPUTE, pipeline)
            command.cmdDispatch(((size.width + 7) / 8).toUInt(), ((size.height + 7) / 8).toUInt(), 1u)
        }
        dispatch(rays, frame.input)
        if (frame.capture) dispatch(checkNotNull(reference), frame.output)
        for (layer in layers.bindings) {
            if (layer != layers.reference) layer.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
        }
    }
}
