package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NValue
import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.flags.VkImageUsageFlags
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkImage
import net.echonolix.caelum.vulkan.structs.*
import java.lang.foreign.MemorySegment

/** All handles must originate from the identical VkDevice owner. */
public class FsrVulkanContext internal constructor(
    public val backend: FsrVulkanBackend,
    state: FsrState,
    version: FsrVersion,
) : FsrContext(state, version) {
    /** Copies the relevant image creation fields immediately. No create-info pointer is retained. */
    public fun image(
        image: VkImage, createInfo: NPointer<VkImageCreateInfo>, state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource {
        requireOpen()
        require(createInfo._address != 0L)
        val description = with(createInfo) {
            FsrResources.describeImageVK(
                imageType.value, format.value, extent.width, extent.height, extent.depth,
                mipLevels, arrayLayers, flags.value.toUInt(), usage.value.toUInt(), additionalUsage,
            )
        }
        return bind(image, description, state)
    }

    public fun image(
        image: VkImage, createInfo: NValue<VkImageCreateInfo>, state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource = image(image, createInfo.ptr(), state, additionalUsage)

    /** Convenience overload for a single-layer, single-mip 2D image with no creation flags. */
    public fun image(
        image: VkImage, format: VkFormat, extent: FsrExtent, usage: VkImageUsageFlags,
        state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource {
        requireOpen()
        val description = FsrResources.describeImageVK(
            1, format.value, extent.width.toUInt(), extent.height.toUInt(), 1u, 1u, 1u, 0u,
            usage.value.toUInt(), additionalUsage,
        )
        return bind(image, description, state)
    }

    private fun bind(image: VkImage, description: FsrResourceDescription, state: UInt): FsrResource {
        require(image.device === backend.device && image.value != 0L) { "Expected a live VkImage on the FSR device" }
        return FsrResource(this, image.value, null, description, state)
    }

    public fun dispatch(commandList: VkCommandBuffer, frame: FsrFrame) {
        record(command(commandList), frame)
    }

    public fun generateReactiveMask(commandList: VkCommandBuffer, frame: FsrReactiveMask) {
        recordMask(command(commandList), frame)
    }

    private fun command(buffer: VkCommandBuffer): MemorySegment {
        require(buffer.device === backend.device && buffer.value != 0L) { "Expected a VkCommandBuffer on the FSR device" }
        return MemorySegment.ofAddress(buffer.value)
    }
}
