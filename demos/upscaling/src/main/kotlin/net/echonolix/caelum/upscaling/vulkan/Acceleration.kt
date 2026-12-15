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
import net.echonolix.caelum.vulkan.unions.*

private class VulkanAcceleration(
    life: Lifetime, vk: VulkanDevice, type: VkAccelerationStructureTypeKHR, geometry: NValue<VkAccelerationStructureGeometryKHR>,
    count: Int, alignment: ULong,
) {
    private val info = life.arena.struct(VkAccelerationStructureBuildGeometryInfoKHR) {
        this.type = type
        mode = VkBuildAccelerationStructureModeKHR.BUILD_KHR
        geometryCount = 1u
        pGeometries = geometry.ptr()
    }
    private val ranges: NPointer<NPointer<VkAccelerationStructureBuildRangeInfoKHR>>
    val handle: VkAccelerationStructureKHR
    val address: ULong

    init {
        val arena = life.arena
        val device = vk.device
        val sizes = arena.struct(VkAccelerationStructureBuildSizesInfoKHR)
        device.getAccelerationStructureBuildSizesKHR(VkAccelerationStructureBuildTypeKHR.DEVICE_KHR, info.ptr(),
            arena.u32(count), sizes.ptr())
        check(sizes.accelerationStructureSize > 0uL && sizes.buildScratchSize > 0uL)
        val storage = VulkanBuffer(life, vk, sizes.accelerationStructureSize,
            VkBufferUsageFlags.ACCELERATION_STRUCTURE_STORAGE_KHR + VkBufferUsageFlags.SHADER_DEVICE_ADDRESS,
            VkMemoryPropertyFlags.DEVICE_LOCAL)
        val scratch = VulkanBuffer(life, vk, sizes.buildScratchSize + alignment - 1uL,
            VkBufferUsageFlags.STORAGE_BUFFER + VkBufferUsageFlags.SHADER_DEVICE_ADDRESS, VkMemoryPropertyFlags.DEVICE_LOCAL)
        val create = arena.struct(VkAccelerationStructureCreateInfoKHR) {
            buffer = storage.buffer
            size = sizes.accelerationStructureSize
            this.type = type
        }
        handle = device.createAccelerationStructureKHR(create.ptr(), null).getOrThrow()
        life.defer { device.destroyAccelerationStructureKHR(handle, null) }
        val location = arena.struct(VkAccelerationStructureDeviceAddressInfoKHR) { accelerationStructure = handle }
        address = device.getAccelerationStructureDeviceAddressKHR(location.ptr())
        check(address != 0uL)
        info.dstAccelerationStructure = handle
        info.scratchData.deviceAddress = ((scratch.address + alignment - 1uL) / alignment) * alignment
        val range = arena.struct(VkAccelerationStructureBuildRangeInfoKHR) { primitiveCount = count.toUInt() }
        ranges = arena.allocateFrom(JAVA_LONG, range._address).pointer()
    }

    fun build(command: VkCommandBuffer) {
        command.cmdBuildAccelerationStructuresKHR(1u, info.ptr(), ranges)
    }
}

internal class VulkanWorld(life: Lifetime, private val vk: VulkanDevice) {
    private val vertices = upload(life, RayScene.vertices.size * 4)
    private val instances = List(IN_FLIGHT) { upload(life, RayScene.INSTANCE_BUFFER_BYTES) }
    private val blas: VulkanAcceleration
    private val top = life.arena.struct(VkAccelerationStructureGeometryKHR) {
        geometryType = VkGeometryTypeKHR.INSTANCES_KHR
        geometry.instances = life.arena.struct(VkAccelerationStructureGeometryInstancesDataKHR) {
            `data`.deviceAddress = instances.first().address
        }.ptr()
    }
    private val tlas: VulkanAcceleration
    val handle get() = tlas.handle
    private val dependency = life.arena.struct(VkMemoryBarrier) {
        srcAccessMask = VkAccessFlags.ACCELERATION_STRUCTURE_WRITE_KHR + VkAccessFlags.ACCELERATION_STRUCTURE_READ_KHR
        dstAccessMask = srcAccessMask
    }
    private var built = false

    init {
        val arena = life.arena
        val props = arena.struct(VkPhysicalDeviceAccelerationStructurePropertiesKHR)
        val all = arena.struct(VkPhysicalDeviceProperties2) { pNext = props.ptr() }
        vk.physical.getPhysicalDeviceProperties2(all.ptr())
        val alignment = props.minAccelerationStructureScratchOffsetAlignment.toULong()
        check(alignment != 0uL)
        vk.evidence.meta("scratchAlignment", alignment)
        vertices.write(arena) { MemorySegment.copy(RayScene.vertices, 0, it, JAVA_FLOAT, 0, RayScene.vertices.size) }
        val bottom = arena.struct(VkAccelerationStructureGeometryKHR) {
            geometryType = VkGeometryTypeKHR.TRIANGLES_KHR
            flags = VkGeometryFlagsKHR.OPAQUE_KHR
            geometry.triangles = arena.struct(VkAccelerationStructureGeometryTrianglesDataKHR) {
                vertexFormat = VkFormat.R32G32B32_SFLOAT
                vertexData.deviceAddress = vertices.address
                vertexStride = 12uL
                maxVertex = (RayScene.vertices.size / 3 - 1).toUInt()
                indexType = VkIndexType.NONE_KHR
            }.ptr()
        }
        blas = VulkanAcceleration(life, vk, VkAccelerationStructureTypeKHR.BOTTOM_LEVEL_KHR, bottom,
            RayScene.vertices.size / 9, alignment)
        tlas = VulkanAcceleration(life, vk, VkAccelerationStructureTypeKHR.TOP_LEVEL_KHR, top,
            RayScene.INSTANCE_COUNT, alignment)
    }

    private fun upload(life: Lifetime, bytes: Int) = VulkanBuffer(life, vk, bytes.toULong(),
        VkBufferUsageFlags.ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_KHR + VkBufferUsageFlags.SHADER_DEVICE_ADDRESS,
        VkMemoryPropertyFlags.HOST_VISIBLE + VkMemoryPropertyFlags.HOST_COHERENT)

    private fun VulkanBuffer.write(arena: Arena, copy: (MemorySegment) -> Unit) {
        val out = arena.allocate(ADDRESS)
        vk.device.mapMemory(memory, 0uL, bytes, VkMemoryMapFlags(0), out.pointer()).getOrThrow()
        try {
            copy(out.get(ADDRESS, 0).reinterpret(bytes.toLong()))
        } finally {
            vk.device.unmapMemory(memory)
        }
    }

    private fun barrier(command: VkCommandBuffer) {
        val stages = VkPipelineStageFlags.ACCELERATION_STRUCTURE_BUILD_KHR + VkPipelineStageFlags.COMPUTE_SHADER
        command.cmdPipelineBarrier(stages, stages, VkDependencyFlags(0), 1u, dependency.ptr(), 0u, nullptr(), 0u, nullptr())
    }

    fun build(arena: Arena, command: VkCommandBuffer, frame: Frame, slot: Int) {
        val upload = instances[slot]
        upload.write(arena) { RayScene.writeInstances(it, frame, blas.address.toLong()) }
        top.geometry.instances.`data`.deviceAddress = upload.address
        if (!built) {
            blas.build(command)
            built = true
        }
        barrier(command)
        tlas.build(command)
        barrier(command)
    }
}
