@file:OptIn(net.echonolix.caelum.UnsafeAPI::class)

package net.echonolix.caelum.upscaling.vulkan

import net.echonolix.caelum.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.providers.*
import net.echonolix.caelum.fsr.FsrVkQueue
import net.echonolix.caelum.fsr.FsrVulkanGenerationBackend
import net.echonolix.caelum.fsr.FsrVulkanSwapchain
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.vulkan.*
import net.echonolix.caelum.vulkan.enums.*
import net.echonolix.caelum.vulkan.flags.*
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.*

internal class Swapchain(
    life: Lifetime,
    private val vk: VulkanDevice,
    val size: Size,
    generation: FsrVulkanGenerationBackend?,
) {
    val chain: VkSwapchainKHR
    val proxy: FsrVulkanSwapchain?
    val format: VkFormat
    val images: List<VulkanImage>
    val acquired: List<VkSemaphore>
    val ready: List<VkSemaphore>
    private val device = vk.device

    init {
        val arena = life.arena
        val caps = arena.struct(VkSurfaceCapabilitiesKHR)
        vk.physical.getPhysicalDeviceSurfaceCapabilitiesKHR(vk.surface, caps.ptr()).getOrThrow()
        val current = caps.currentExtent
        if (current.width != UInt.MAX_VALUE && (current.width.toInt() != size.width || current.height.toInt() != size.height)) {
            throw Unsupported("Window framebuffer ${current.width}x${current.height} differs from requested $size")
        }
        var usage = VkImageUsageFlags.COLOR_ATTACHMENT + VkImageUsageFlags.TRANSFER_SRC
        if (vk.options.generation != Generation.OFF) usage += VkImageUsageFlags.TRANSFER_DST
        if (vk.options.generation == Generation.FSR) usage += VkImageUsageFlags.SAMPLED
        if (usage !in caps.supportedUsageFlags) throw Unsupported("Surface cannot read back rendered images")
        val count = arena.u32()
        vk.physical.getPhysicalDeviceSurfaceFormatsKHR(vk.surface, count, null).getOrThrow()
        val formats = arena.array(VkSurfaceFormatKHR, count.value.toInt())
        vk.physical.getPhysicalDeviceSurfaceFormatsKHR(vk.surface, count, formats.ptr()).getOrThrow()
        val selected = (0 until count.value.toInt()).map { formats[it.toLong()] }.firstOrNull {
            it.colorSpace == VkColorSpaceKHR.SRGB_NONLINEAR_KHR &&
                (it.format == VkFormat.B8G8R8A8_UNORM || it.format == VkFormat.R8G8B8A8_UNORM)
        } ?: throw Unsupported("No SDR UNORM swapchain format")
        format = selected.format
        val mode = if (vk.options.generation == Generation.DLSS) {
            vk.physical.getPhysicalDeviceSurfacePresentModesKHR(vk.surface, count, null).getOrThrow()
            val modes = arena.allocate(JAVA_INT, count.value.toLong())
            vk.physical.getPhysicalDeviceSurfacePresentModesKHR(vk.surface, count, modes.pointer()).getOrThrow()
            if (VkPresentModeKHR.IMMEDIATE_KHR.value !in modes.toArray(JAVA_INT)) throw Unsupported("DLSS-G requires immediate present")
            VkPresentModeKHR.IMMEDIATE_KHR
        } else VkPresentModeKHR.FIFO_KHR
        vk.evidence.meta("presentMode", mode)
        val info = arena.struct(VkSwapchainCreateInfoKHR) {
            surface = vk.surface
            minImageCount = maxOf(2u, caps.minImageCount)
            imageFormat = selected.format
            imageColorSpace = selected.colorSpace
            imageExtent.width = size.width.toUInt()
            imageExtent.height = size.height.toUInt()
            imageArrayLayers = 1u
            imageUsage = usage
            imageSharingMode = VkSharingMode.EXCLUSIVE
            preTransform = caps.currentTransform
            compositeAlpha = VkCompositeAlphaFlagsKHR.OPAQUE_KHR
            presentMode = mode
            clipped = 1u
        }
        val handles: List<VkImage>
        if (generation != null) {
            val selected = generation.recordVersions(vk.evidence)
            vk.evidence.meta("swapchainOverride", selected)
            fun queue(index: Int) = FsrVkQueue(vk.queues[index], vk.queueFamily)
            proxy = life.own(generation.createSwapchain(info.ptr(), queue(0), queue(1), queue(2), queue(3), versionId = selected.id))
            chain = proxy.swapchain
            handles = proxy.images()
        } else {
            proxy = null
            chain = device.createSwapchainKHR(info.ptr(), null).getOrThrow()
            life.defer { device.destroySwapchainKHR(chain, null) }
            device.getSwapchainImagesKHR(chain, count, null).getOrThrow()
            val array = arena.allocate(JAVA_LONG, count.value.toLong())
            device.getSwapchainImagesKHR(chain, count, array.pointer<VkImageHandle>()).getOrThrow()
            handles = List(count.value.toInt()) {
                VkImage.fromNativeData(device, array.getAtIndex(JAVA_LONG, it.toLong()))
            }
        }
        images = handles.map { image ->
            VulkanImage(life, vk, image, size, format, usage, if (format == VkFormat.B8G8R8A8_UNORM) Pixels.BGRA else Pixels.RGBA)
        }
        val semaphore = arena.struct(VkSemaphoreCreateInfo)
        fun binary(): VkSemaphore {
            val value = device.createSemaphore(semaphore.ptr(), null).getOrThrow()
            life.defer { device.destroySemaphore(value, null) }
            return value
        }
        acquired = List(IN_FLIGHT) { binary() }
        // Presentation can outlive the queue submission fence. Reuse the signal
        // semaphore only after the same swapchain image has been acquired again.
        ready = List(images.size) { binary() }
        vk.evidence.meta("surfaceFormat", format)
        vk.evidence.meta("swapchainImages", images.size)
    }

    fun acquire(arena: Arena, slot: Int): Int {
        val index = arena.u32(-1)
        // Preserve VK_TIMEOUT and VK_NOT_READY. The generated Result<Unit>
        // overload intentionally folds all nonnegative Vulkan statuses together.
        val code = proxy?.acquire(TIMEOUT.toULong(), acquired[slot], null, index)
            ?: device.funcContainer.vkAcquireNextImageKHR.invokeExact(
            device.nativeValue, chain.nativeValue, TIMEOUT, acquired[slot].nativeValue, 0L, index._address,
        ) as Int
        checkVk("vkAcquireNextImageKHR", code, true)
        return index.value.toInt().also { check(it in images.indices) }
    }

    fun present(arena: Arena, index: Int): String {
        val present = arena.struct(VkPresentInfoKHR) {
            waitSemaphoreCount = 1u
            pWaitSemaphores = arena.handle(ready[index])
            swapchainCount = 1u
            pSwapchains = arena.handle(chain)
            pImageIndices = arena.u32(index)
        }
        val code = proxy?.present(vk.queue, present.ptr())
            ?: device.funcContainer.vkQueuePresentKHR.invokeExact(vk.queue.nativeValue, present._address) as Int
        return checkVk("vkQueuePresentKHR", code, true).toString()
    }
}

private class CommandSlot(life: Lifetime, private val vk: VulkanDevice) {
    val command: VkCommandBuffer
    private val device = vk.device
    private val pool: VkCommandPool
    val fence: VkFence
    val fencePtr: NPointer<VkFenceHandle>
    var pending = 0L

    init {
        val arena = life.arena
        val poolCreate = arena.struct(VkCommandPoolCreateInfo) { queueFamilyIndex = vk.queueFamily }
        pool = device.createCommandPool(poolCreate.ptr(), null).getOrThrow()
        life.defer { device.destroyCommandPool(pool, null) }
        val allocate = arena.struct(VkCommandBufferAllocateInfo) {
            commandPool = pool
            level = VkCommandBufferLevel.PRIMARY
            commandBufferCount = 1u
        }
        val out = arena.allocate(JAVA_LONG)
        device.allocateCommandBuffers(allocate.ptr(), out.pointer<VkCommandBufferHandle>()).getOrThrow()
        command = VkCommandBuffer.fromNativeData(pool, out.get(JAVA_LONG, 0))
        fence = device.createFence(arena.struct(VkFenceCreateInfo).ptr(), null).getOrThrow()
        life.defer { device.destroyFence(fence, null) }
        fencePtr = arena.handle(fence)
    }

    fun begin(arena: Arena) {
        check(pending == 0L)
        device.resetCommandPool(pool, VkCommandPoolResetFlags(0)).getOrThrow()
        val begin = arena.struct(VkCommandBufferBeginInfo) { flags = VkCommandBufferUsageFlags.ONE_TIME_SUBMIT }
        command.beginCommandBuffer(begin.ptr()).getOrThrow()
    }

    fun waitForSubmitted() {
        if (pending == 0L) return
        val code = device.funcContainer.vkWaitForFences.invokeExact(
            device.nativeValue, 1, fencePtr._address, 1, TIMEOUT,
        ) as Int
        checkVk("vkWaitForFences", code)
        pending = 0L
    }
}

internal class Commands(life: Lifetime, private val vk: VulkanDevice) {
    private val device = vk.device
    private val slots = List(IN_FLIGHT) { CommandSlot(life, vk) }
    private val queries: VkQueryPool?
    private var submitted = 0L
    private var recording = 0
    val command get() = slots[recording].command

    init {
        queries = if (vk.timestampBits == 0) null else {
            val info = life.arena.struct(VkQueryPoolCreateInfo) {
                queryType = VkQueryType.TIMESTAMP
                queryCount = (2 * IN_FLIGHT).toUInt()
            }
            val pool = device.createQueryPool(info.ptr(), null).getOrThrow()
            life.defer { device.destroyQueryPool(pool, null) }
            pool
        }
    }

    fun begin(arena: Arena, tick: Tick? = null) {
        recording = tick?.slot ?: 0
        slots[recording].begin(arena)
        if (tick != null && queries != null) {
            val first = (2 * recording).toUInt()
            command.cmdResetQueryPool(queries, first, 2u)
            command.cmdWriteTimestamp(VkPipelineStageFlags.TOP_OF_PIPE, queries, first)
        }
    }

    fun submit(arena: Arena, tick: Tick? = null, chain: Swapchain? = null, index: Int = 0): Pair<Long, String> {
        val slot = slots[recording]
        check(recording == (tick?.slot ?: 0) && (tick == null) == (chain == null))
        if (tick != null && queries != null) {
            command.cmdWriteTimestamp(VkPipelineStageFlags.BOTTOM_OF_PIPE, queries, (2 * recording + 1).toUInt())
        }
        command.endCommandBuffer().getOrThrow()
        val submit = arena.struct(VkSubmitInfo) {
            commandBufferCount = 1u
            pCommandBuffers = arena.handle(command)
            if (chain != null) {
                waitSemaphoreCount = 1u
                pWaitSemaphores = arena.handle(chain.acquired[recording])
                pWaitDstStageMask = arena.allocateFrom(JAVA_INT, VkPipelineStageFlags.ALL_COMMANDS.value).pointer()
                signalSemaphoreCount = 1u
                pSignalSemaphores = arena.handle(chain.ready[index])
            }
        }
        device.resetFences(1u, slot.fencePtr).getOrThrow()
        vk.queue.queueSubmit(1u, submit.ptr(), slot.fence).getOrThrow()
        slot.pending = ++submitted
        if (chain == null || tick == null) {
            slot.waitForSubmitted()
            return submitted to "setup"
        }
        tick.mark(Stage.SUBMIT_END)
        tick.mark(Stage.PRESENT_START)
        val result = chain.present(arena, index)
        tick.mark(Stage.PRESENT_END)
        return submitted to result
    }

    fun collect(arena: Arena, tick: Tick, fence: Long): Long? {
        val slot = slots[tick.slot]
        check(slot.pending == fence)
        slot.waitForSubmitted()
        if (queries == null) return null
        val ticks = arena.allocate(JAVA_LONG, 2)
        device.getQueryPoolResults(queries, (2 * tick.slot).toUInt(), 2u, 16L, ticks.pointer<NUInt64>(), 8uL,
            VkQueryResultFlags.`64_BIT` + VkQueryResultFlags.WAIT).getOrThrow()
        return elapsedNs(ticks.get(JAVA_LONG, 0L), ticks.get(JAVA_LONG, 8L), vk.timestampPeriod, vk.timestampBits)
    }

    fun drain(proxy: FsrVulkanSwapchain? = null) {
        slots.forEach { it.waitForSubmitted() }
        // vkDeviceWaitIdle needs exclusive host access to every queue, including FSR's workers.
        proxy?.waitForPresents()
        device.deviceWaitIdle().getOrThrow()
    }
}
