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
import net.echonolix.caelum.vulkan.unions.VkClearColorValue
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.*

internal fun VulkanDevice.allocate(
    arena: Arena, requirements: NValue<VkMemoryRequirements>, usage: VkMemoryPropertyFlags,
    deviceAddress: Boolean = false,
): VkDeviceMemory {
    val index = memoryTypes.indices.firstOrNull {
        requirements.memoryTypeBits and (1u shl it) != 0u && usage in memoryTypes[it]
    } ?: throw Unsupported("No compatible memory type for $usage")
    val allocation = arena.struct(VkMemoryAllocateInfo) {
        if (deviceAddress) pNext = arena.struct(VkMemoryAllocateFlagsInfo) {
            flags = VkMemoryAllocateFlags.DEVICE_ADDRESS
        }.ptr()
        allocationSize = requirements.size
        memoryTypeIndex = index.toUInt()
    }
    val out = arena.allocate(JAVA_LONG)
    device.allocateMemory(allocation.ptr(), null, out.pointer<VkDeviceMemoryHandle>()).getOrThrow()
    return VkDeviceMemory.fromNativeData(device, out.get(JAVA_LONG, 0))
}

private fun imageFormatFeatures(usage: VkImageUsageFlags): VkFormatFeatureFlags {
    var required = VkFormatFeatureFlags(0)
    if (VkImageUsageFlags.SAMPLED in usage) required += VkFormatFeatureFlags.SAMPLED_IMAGE
    if (VkImageUsageFlags.COLOR_ATTACHMENT in usage) required += VkFormatFeatureFlags.COLOR_ATTACHMENT
    if (VkImageUsageFlags.DEPTH_STENCIL_ATTACHMENT in usage) required += VkFormatFeatureFlags.DEPTH_STENCIL_ATTACHMENT
    if (VkImageUsageFlags.STORAGE in usage) required += VkFormatFeatureFlags.STORAGE_IMAGE
    if (VkImageUsageFlags.TRANSFER_SRC in usage) required += VkFormatFeatureFlags.TRANSFER_SRC
    if (VkImageUsageFlags.TRANSFER_DST in usage) required += VkFormatFeatureFlags.TRANSFER_DST
    return required
}

internal fun Lifetime.image(vk: VulkanDevice, size: Size, format: VkFormat, pixels: Pixels, usage: VkImageUsageFlags): VulkanImage {
    val props = arena.struct(VkFormatProperties)
    vk.physical.getPhysicalDeviceFormatProperties(format, props.ptr())
    if (imageFormatFeatures(usage) !in props.optimalTilingFeatures) throw Unsupported("$format lacks required $usage")
    val info = arena.struct(VkImageCreateInfo) {
        imageType = VkImageType.`2D`
        this.format = format
        extent.width = size.width.toUInt()
        extent.height = size.height.toUInt()
        extent.depth = 1u
        mipLevels = 1u
        arrayLayers = 1u
        samples = VkSampleCountFlags.`1_BIT`
        tiling = VkImageTiling.OPTIMAL
        this.usage = usage
        sharingMode = VkSharingMode.EXCLUSIVE
        initialLayout = VkImageLayout.UNDEFINED
    }
    val image = vk.device.createImage(info.ptr(), null).getOrThrow()
    var owned: VkDeviceMemory? = null
    defer {
        vk.device.destroyImage(image, null)
        owned?.let { vk.device.freeMemory(it, null) }
    }
    val requirements = arena.struct(VkMemoryRequirements)
    vk.device.getImageMemoryRequirements(image, requirements.ptr())
    val memory = vk.allocate(arena, requirements, VkMemoryPropertyFlags.DEVICE_LOCAL)
    owned = memory
    vk.device.bindImageMemory(image, memory, 0uL).getOrThrow()
    return VulkanImage(this, vk, image, size, format, usage, pixels, memory)
}

internal class VulkanLayers(life: Lifetime, vk: VulkanDevice, chain: Swapchain) {
    private val usage = VkImageUsageFlags.SAMPLED + VkImageUsageFlags.COLOR_ATTACHMENT + VkImageUsageFlags.TRANSFER_SRC
    val scene = life.image(vk, chain.size, chain.format, chain.images.first().pixels, usage)
    val ui = life.image(vk, chain.size, chain.format, chain.images.first().pixels, usage)
}

internal class VulkanImage(
    life: Lifetime,
    vk: VulkanDevice,
    val image: VkImage,
    val size: Size,
    val format: VkFormat,
    val usage: VkImageUsageFlags,
    val pixels: Pixels,
    val memory: VkDeviceMemory? = null,
) {
    val aspect = if (format == VkFormat.D32_SFLOAT) VkImageAspectFlags.DEPTH else VkImageAspectFlags.COLOR
    val view: VkImageView
    val range = life.arena.struct(VkImageSubresourceRange) {
        aspectMask = aspect
        levelCount = 1u
        layerCount = 1u
    }
    private var layout = VkImageLayout.UNDEFINED

    init {
        val info = life.arena.struct(VkImageViewCreateInfo) {
            image = this@VulkanImage.image
            viewType = VkImageViewType.`2D`
            format = this@VulkanImage.format
            subresourceRange = range.ptr()
        }
        view = vk.device.createImageView(info.ptr(), null).getOrThrow()
        life.defer { vk.device.destroyImageView(view, null) }
    }

    /** Acquired images are completely overwritten. A proxy may leave a different
     * internal layout in each buffer, so no previous contents are preserved. */
    fun discardAcquired() {
        check(memory == null)
        layout = VkImageLayout.UNDEFINED
    }

    fun transition(arena: Arena, command: VkCommandBuffer, to: VkImageLayout, force: Boolean = false) {
        if (!force && to == layout && to != VkImageLayout.GENERAL) return
        val barrier = arena.struct(VkImageMemoryBarrier) {
            oldLayout = layout
            newLayout = to
            srcAccessMask = access(layout)
            dstAccessMask = access(to)
            srcQueueFamilyIndex = UInt.MAX_VALUE
            dstQueueFamilyIndex = UInt.MAX_VALUE
            image = this@VulkanImage.image
            subresourceRange = range.ptr()
        }
        // Vendor passes may mix graphics and compute. The demo uses one queue
        // and preserves all preceding reads/writes across the layout changes.
        command.cmdPipelineBarrier(VkPipelineStageFlags.ALL_COMMANDS, VkPipelineStageFlags.ALL_COMMANDS,
            VkDependencyFlags(0), 0u, nullptr(), 0u, nullptr(), 1u, barrier.ptr())
        layout = to
    }

    fun clear(arena: Arena, command: VkCommandBuffer, value: Float) {
        transition(arena, command, VkImageLayout.TRANSFER_DST_OPTIMAL)
        val rgba = arena.allocateFrom(JAVA_FLOAT, value, value, value, value)
        command.cmdClearColorImage(image, layout, rgba.pointer<VkClearColorValue>(), 1u, range.ptr())
    }

    private fun access(layout: VkImageLayout): VkAccessFlags = when (layout) {
        VkImageLayout.UNDEFINED, VkImageLayout.PRESENT_SRC_KHR -> VkAccessFlags(0)
        VkImageLayout.COLOR_ATTACHMENT_OPTIMAL -> VkAccessFlags.COLOR_ATTACHMENT_WRITE
        VkImageLayout.DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
            VkAccessFlags.DEPTH_STENCIL_ATTACHMENT_WRITE + VkAccessFlags.DEPTH_STENCIL_ATTACHMENT_READ
        VkImageLayout.SHADER_READ_ONLY_OPTIMAL -> VkAccessFlags.SHADER_READ
        // NGX also clears the output in GENERAL during Evaluate.
        VkImageLayout.GENERAL -> VkAccessFlags.SHADER_WRITE + VkAccessFlags.SHADER_READ + VkAccessFlags.TRANSFER_WRITE
        VkImageLayout.TRANSFER_SRC_OPTIMAL -> VkAccessFlags.TRANSFER_READ
        VkImageLayout.TRANSFER_DST_OPTIMAL -> VkAccessFlags.TRANSFER_WRITE
        else -> error("Unexpected image layout $layout")
    }
}

internal class VulkanImages(life: Lifetime, vk: VulkanDevice, input: Size, display: Size) {
    private val sampled = VkImageUsageFlags.TRANSFER_SRC + VkImageUsageFlags.SAMPLED
    private val trace = vk.options.ray != RayMode.OFF
    private val render = sampled + if (trace) VkImageUsageFlags.STORAGE else VkImageUsageFlags.COLOR_ATTACHMENT
    val color = life.image(vk, input, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render)
    val motion = life.image(vk, input, VkFormat.R16G16_SFLOAT, Pixels.MOTION, render)
    val depth = if (trace) life.image(vk, input, VkFormat.R32_SFLOAT, Pixels.DEPTH, render)
        else life.image(vk, input, VkFormat.D32_SFLOAT, Pixels.DEPTH, sampled + VkImageUsageFlags.DEPTH_STENCIL_ATTACHMENT)
    val rays = if (trace) RayLayers(
        life.image(vk, input, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render),
        life.image(vk, input, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render),
        life.image(vk, input, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render),
        life.image(vk, input, VkFormat.R32_SFLOAT, Pixels.DEPTH, render),
        life.image(vk, display, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render),
    ) else null
    val exposure = life.image(vk, Size(1, 1), VkFormat.R32_SFLOAT, Pixels.DEPTH, VkImageUsageFlags.SAMPLED + VkImageUsageFlags.TRANSFER_DST)
    // The signed FSR 3.1.6 Vulkan provider declares Rgba32f for rw_upscaled_output
    // and R32f for rw_output_autoreactive. Bind matching storage image views.
    private val amd = vk.options.mode == Mode.FSR
    val output = life.image(vk, display,
        if (amd) VkFormat.R32G32B32A32_SFLOAT else VkFormat.R16G16B16A16_SFLOAT,
        if (amd) Pixels.HDR32 else Pixels.HDR, sampled + VkImageUsageFlags.STORAGE + VkImageUsageFlags.TRANSFER_DST)
    val opaque = if (vk.options.mask == ReactiveMask.SDK) life.image(vk, input, VkFormat.R16G16B16A16_SFLOAT, Pixels.HDR, render) else null
    val materialMask = if (vk.options.mask == ReactiveMask.MATERIAL) life.image(vk, input, VkFormat.R8_UNORM, Pixels.MASK, render) else null
    val mask = if (opaque != null) life.image(vk, input, VkFormat.R8_UNORM, Pixels.MASK, sampled + VkImageUsageFlags.TRANSFER_DST) else materialMask
    val maskStorage = if (opaque != null) life.image(vk, input, VkFormat.R32_SFLOAT, Pixels.DEPTH,
        VkImageUsageFlags.STORAGE + VkImageUsageFlags.TRANSFER_SRC) else null

    init {
        if (maskStorage != null) {
            val capabilities = life.arena.struct(VkFormatProperties)
            vk.physical.getPhysicalDeviceFormatProperties(VkFormat.R32_SFLOAT, capabilities.ptr())
            if (VkFormatFeatureFlags.BLIT_SRC !in capabilities.optimalTilingFeatures) throw Unsupported("Cannot blit mask source")
            vk.physical.getPhysicalDeviceFormatProperties(VkFormat.R8_UNORM, capabilities.ptr())
            if (VkFormatFeatureFlags.BLIT_DST !in capabilities.optimalTilingFeatures) throw Unsupported("Cannot blit mask destination")
        }
    }

    fun convertMask(arena: Arena, command: VkCommandBuffer) {
        val storage = checkNotNull(maskStorage)
        val sampledMask = checkNotNull(mask)
        storage.transition(arena, command, VkImageLayout.TRANSFER_SRC_OPTIMAL)
        sampledMask.transition(arena, command, VkImageLayout.TRANSFER_DST_OPTIMAL)
        val region = arena.struct(VkImageBlit) {
            srcSubresource.aspectMask = VkImageAspectFlags.COLOR
            srcSubresource.layerCount = 1u
            dstSubresource.aspectMask = VkImageAspectFlags.COLOR
            dstSubresource.layerCount = 1u
            for (offset in listOf(srcOffsets[1L], dstOffsets[1L])) {
                offset.x = storage.size.width
                offset.y = storage.size.height
                offset.z = 1
            }
        }
        command.cmdBlitImage(storage.image, VkImageLayout.TRANSFER_SRC_OPTIMAL, sampledMask.image,
            VkImageLayout.TRANSFER_DST_OPTIMAL, 1u, region.ptr(), VkFilter.NEAREST)
        sampledMask.transition(arena, command, VkImageLayout.SHADER_READ_ONLY_OPTIMAL)
    }

    val targets = listOf(color, motion, depth, output)
}

internal class VulkanBuffer(
    life: Lifetime, vk: VulkanDevice, val bytes: ULong, usageFlags: VkBufferUsageFlags, properties: VkMemoryPropertyFlags,
) {
    val buffer: VkBuffer
    val memory: VkDeviceMemory
    val address: ULong

    init {
        require(bytes > 0uL)
        val arena = life.arena
        val info = arena.struct(VkBufferCreateInfo) {
            size = bytes
            usage = usageFlags
            sharingMode = VkSharingMode.EXCLUSIVE
        }
        buffer = vk.device.createBuffer(info.ptr(), null).getOrThrow()
        var owned: VkDeviceMemory? = null
        life.defer {
            vk.device.destroyBuffer(buffer, null)
            owned?.let { vk.device.freeMemory(it, null) }
        }
        val requirements = arena.struct(VkMemoryRequirements)
        vk.device.getBufferMemoryRequirements(buffer, requirements.ptr())
        val addressable = VkBufferUsageFlags.SHADER_DEVICE_ADDRESS in usageFlags
        memory = vk.allocate(arena, requirements, properties, addressable)
        owned = memory
        vk.device.bindBufferMemory(buffer, memory, 0uL).getOrThrow()
        address = if (addressable) {
            val location = arena.struct(VkBufferDeviceAddressInfo) { buffer = this@VulkanBuffer.buffer }
            vk.device.getBufferDeviceAddress(location.ptr()).also { check(it != 0uL) }
        } else 0uL
    }
}

internal class VulkanReadback(life: Lifetime, private val vk: VulkanDevice, private val source: VulkanImage) {
    private val size = source.size
    private val pitch = size.width * source.pixels.bytes
    private val byteCount = size.height.toLong() * pitch
    private val staging = VulkanBuffer(life, vk, byteCount.toULong(), VkBufferUsageFlags.TRANSFER_DST,
        VkMemoryPropertyFlags.HOST_VISIBLE + VkMemoryPropertyFlags.HOST_COHERENT)
    private val buffer get() = staging.buffer
    private val memory get() = staging.memory
    private val copy = life.arena.struct(VkBufferImageCopy) {
        imageSubresource.aspectMask = source.aspect
        imageSubresource.layerCount = 1u
        imageExtent.width = size.width.toUInt()
        imageExtent.height = size.height.toUInt()
        imageExtent.depth = 1u
    }

    fun recordCopy(arena: Arena, command: VkCommandBuffer) {
        source.transition(arena, command, VkImageLayout.TRANSFER_SRC_OPTIMAL)
        command.cmdCopyImageToBuffer(source.image, VkImageLayout.TRANSFER_SRC_OPTIMAL, buffer, 1u, copy.ptr())
        val barrier = arena.struct(VkBufferMemoryBarrier) {
            srcAccessMask = VkAccessFlags.TRANSFER_WRITE
            dstAccessMask = VkAccessFlags.HOST_READ
            srcQueueFamilyIndex = UInt.MAX_VALUE
            dstQueueFamilyIndex = UInt.MAX_VALUE
            this.buffer = this@VulkanReadback.buffer
            this.size = byteCount.toULong()
        }
        command.cmdPipelineBarrier(VkPipelineStageFlags.TRANSFER, VkPipelineStageFlags.HOST, VkDependencyFlags(0),
            0u, nullptr(), 1u, barrier.ptr(), 0u, nullptr())
    }

    fun read(arena: Arena): Image {
        val out = arena.allocate(ADDRESS)
        vk.device.mapMemory(memory, 0uL, byteCount.toULong(), VkMemoryMapFlags(0), out.pointer()).getOrThrow()
        try {
            val bytes = out.get(ADDRESS, 0).reinterpret(byteCount).toArray(JAVA_BYTE)
            return Image(size, source.pixels, source.image.nativeValue, pitch, bytes)
        } finally {
            vk.device.unmapMemory(memory)
        }
    }
}
