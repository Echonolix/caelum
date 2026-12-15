package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NUInt32
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.VkHdrMetadataEXT
import net.echonolix.caelum.vulkan.structs.VkPresentInfoKHR
import net.echonolix.caelum.vulkan.structs.VkSwapchainCreateInfoKHR
import net.echonolix.caelum.vulkan.structs.oldSwapchain
import net.echonolix.caelum.vulkan.structs.pSwapchains
import net.echonolix.caelum.vulkan.structs.swapchainCount
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/** Every non-null submit callback is PFN_vkQueueSubmitFFXAPI and must live through proxy destruction. */
public class FsrVkQueue(
    public val queue: VkQueue,
    public val familyIndex: UInt,
    public val submit: MemorySegment = MemorySegment.NULL,
) {
    internal fun write(device: VkDevice, output: NPointer<VkQueueInfoFFXAPI>) {
        require(queue.device === device && queue.value != 0L) { "Wrong-device or null FG queue" }
        require(submit.isNative && submit.scope().isAlive) { "Invalid FG queue submit callback" }
        output.queue = NPointer<net.echonolix.caelum.NType>(queue.value)
        output.familyIndex = familyIndex
        output.submitFunc = submit.pointer()
    }
}

/** Original signatures. The three FFX-specific swapchain operations differ from ordinary Vulkan. */
public object FsrGenerationDescriptors {
    public val DISPATCH_CALLBACK: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
    public val PRESENT_CALLBACK: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
    public val WAIT_CALLBACK: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG)
    public val QUEUE_SUBMIT: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS)
    public val CREATE: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    public val DESTROY: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    public val IMAGES: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    public val ACQUIRE: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS)
    public val PRESENT: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
    public val HDR_METADATA: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    public val LAST_PRESENT_COUNT: FunctionDescriptor = FunctionDescriptor.of(JAVA_LONG, ADDRESS)
}

public class FsrVulkanException internal constructor(
    public val operation: String, public val result: Int,
) : IllegalStateException("$operation returned VkResult $result")

private fun Int.checkVk(operation: String) {
    if (this != 0) throw FsrVulkanException(operation, this)
}

internal class FsrVkReplacements(desc: NPointer<FfxQueryDescSwapchainReplacementFunctionsVK>) {
    private fun bind(pointer: NPointer<*>, type: FunctionDescriptor, name: String): MethodHandle {
        check(pointer._address != 0L) { "AMD returned a null replacement for $name" }
        return Linker.nativeLinker().downcallHandle(pointer.segment, type)
    }

    val destroy = bind(desc.pOutDestroySwapchainFFXAPI, FsrGenerationDescriptors.DESTROY, "vkDestroySwapchainFFXAPI")
    val create = bind(desc.pOutCreateSwapchainFFXAPI, FsrGenerationDescriptors.CREATE, "vkCreateSwapchainFFXAPI")
    val images = bind(desc.pOutGetSwapchainImagesKHR, FsrGenerationDescriptors.IMAGES, "vkGetSwapchainImagesKHR")
    val acquire = bind(desc.pOutAcquireNextImageKHR, FsrGenerationDescriptors.ACQUIRE, "vkAcquireNextImageKHR")
    val present = bind(desc.pOutQueuePresentKHR, FsrGenerationDescriptors.PRESENT, "vkQueuePresentKHR")
    val count = bind(desc.pOutGetLastPresentCountFFXAPI, FsrGenerationDescriptors.LAST_PRESENT_COUNT, "getLastPresentCountFFXAPI")
    val hdr = if (desc.pOutSetHdrMetadataEXT._address == 0L) null
        else bind(desc.pOutSetHdrMetadataEXT, FsrGenerationDescriptors.HDR_METADATA, "vkSetHdrMetadataEXT")
}

public class FsrVulkanGenerationBackend internal constructor(
    private val vk: FsrVulkanBackend,
) : FsrGenerationBackend(vk, FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK) {
    /**
     * The SDK consumes [replace] at creation. Drop the old handle and its cleanup action before
     * handing it over. Keep the queues, any submit stubs and create-info pointees alive.
     */
    public fun createSwapchain(
        info: NPointer<VkSwapchainCreateInfoKHR>,
        gameQueue: FsrVkQueue,
        asyncComputeQueue: FsrVkQueue,
        presentQueue: FsrVkQueue,
        imageAcquireQueue: FsrVkQueue,
        composeOnPresentQueue: Boolean = true,
        versionId: ULong? = null,
        replace: VkSwapchainKHR? = null,
    ): FsrVulkanSwapchain {
        require(info._address != 0L)
        require(replace == null || replace.device === vk.device && replace.value != 0L) { "Foreign swapchain" }
        val previous = replace?.value ?: 0L
        require(info.oldSwapchain.value == 0L || info.oldSwapchain.value == previous) {
            "VkSwapchainCreateInfoKHR.oldSwapchain must match the handle transferred to FSR"
        }
        val queues = listOf(gameQueue, asyncComputeQueue, presentQueue, imageAcquireQueue)
        for (aliases in queues.groupBy { it.queue.value }.values) {
            require(aliases.size == 1 || aliases.all { it.submit.address() != 0L }) {
                "Use separate FG queues or synchronize every alias with PFN_vkQueueSubmitFFXAPI"
            }
        }
        val state = state(versionId, swapchain = true)
        val device = MemorySegment.ofAddress(vk.device.value)
        val slot = state.arena.allocate(ADDRESS)
        val functions = FfxQueryDescSwapchainReplacementFunctionsVK.allocate(state.scope)
        try {
            slot.set(ADDRESS, 0, MemorySegment.ofAddress(previous))
            val desc = FfxCreateContextDescFrameGenerationSwapChainVK.allocate(state.scope) {
                physicalDevice = MemorySegment.ofAddress(vk.device.physicalDevice.value).pointer()
                this.device = device.pointer()
                swapchain = NPointer(slot.address())
                val bytes = VkSwapchainCreateInfoKHR.layout.byteSize()
                check(bytes == FfxVkSwapchainCreateInfoKHR.layout.byteSize())
                MemorySegment.copy(info.segment.reinterpret(bytes), 0, createInfo.segment.reinterpret(bytes), 0, bytes)
                gameQueue.write(vk.device, this.gameQueue)
                asyncComputeQueue.write(vk.device, this.asyncComputeQueue)
                presentQueue.write(vk.device, this.presentQueue)
                imageAcquireQueue.write(vk.device, this.imageAcquireQueue)
            }
            val version = FfxCreateContextDescFrameGenerationSwapChainVersionVK.allocate(state.scope)
            val mode = FfxCreateContextDescFrameGenerationSwapChainModeVK.allocate(state.scope) {
                this.composeOnPresentQueue = if (composeOnPresentQueue) 1u else 0u
            }
            state.create(desc.header, version.header, listOf(mode.header))
            val result = slot.get(ADDRESS, 0)
            check(result.address() != 0L) { "FSR returned a null replacement swapchain" }
            state.query(functions.header)
            return FsrVulkanSwapchain(this, state, vk.device, result, FsrVkReplacements(functions.ptr()), queues)
        } catch (failure: Throwable) {
            val destroy = functions.pOutDestroySwapchainFFXAPI
            val result = slot.get(ADDRESS, 0)
            val live = state.live
            failure.closeAfterFailure(state)
            if (live && !state.live && result.address() != 0L && destroy._address != 0L) {
                try {
                    Linker.nativeLinker().downcallHandle(destroy.segment, FsrGenerationDescriptors.DESTROY)
                        .invokeExact(device, result, MemorySegment.NULL, result)
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }
}

public class FsrVulkanSwapchain internal constructor(
    backend: FsrVulkanGenerationBackend, state: FsrEffectState,
    private val device: VkDevice, handle: MemorySegment, private val replacements: FsrVkReplacements,
    private val queues: List<FsrVkQueue>,
) : FsrSwapchain(backend, state) {
    private val nativeDevice = MemorySegment.ofAddress(device.value)
    internal override var address: MemorySegment = handle
        private set
    private var current = VkSwapchainKHR.fromNativeData(device, handle.address())

    /** Use this handle in VkPresentInfoKHR. Never pass it to the original Vulkan dispatch. */
    public val swapchain: VkSwapchainKHR get() {
        state.requireOpen()
        return current
    }

    public fun images(): List<VkImage> = Arena.ofConfined().use { arena ->
        state.requireOpen()
        val count = arena.allocate(JAVA_INT)
        (replacements.images.invokeExact(nativeDevice, address, count, MemorySegment.NULL) as Int)
            .checkVk("vkGetSwapchainImagesKHR(count)")
        val capacity = count.get(JAVA_INT, 0)
        check(capacity > 0) { "Empty FSR swapchain" }
        val values = arena.allocate(ADDRESS, capacity.toLong())
        (replacements.images.invokeExact(nativeDevice, address, count, values) as Int)
            .checkVk("vkGetSwapchainImagesKHR")
        val size = count.get(JAVA_INT, 0)
        check(size in 1..capacity) { "Unexpected FSR swapchain image count $size" }
        List(size) { index ->
            val image = values.getAtIndex(ADDRESS, index.toLong()).address()
            check(image != 0L) { "Null FSR swapchain image $index" }
            VkImage.fromNativeData(device, image)
        }
    }

    /** Return the unmodified VkResult, including VK_SUBOPTIMAL_KHR and VK_ERROR_OUT_OF_DATE_KHR. */
    public fun acquire(timeout: ULong, semaphore: VkSemaphore?, fence: VkFence?, imageIndex: NPointer<NUInt32>): Int {
        state.requireOpen()
        require(imageIndex._address != 0L && (semaphore != null || fence != null))
        require(semaphore == null || semaphore.device === device && semaphore.value != 0L)
        require(fence == null || fence.device === device && fence.value != 0L)
        return replacements.acquire.invokeExact(
            nativeDevice, address, timeout.toLong(), MemorySegment.ofAddress(semaphore?.value ?: 0L),
            MemorySegment.ofAddress(fence?.value ?: 0L), imageIndex.segment,
        ) as Int
    }

    /** Present one frame through the replacement. Uses the application's game queue. */
    public fun present(queue: VkQueue, info: NPointer<VkPresentInfoKHR>): Int {
        state.requireOpen()
        require(queue.device === device && queue.value == queues[0].queue.value) { "Use the registered game queue for present" }
        require(info._address != 0L && info.swapchainCount == 1u && info.pSwapchains._address != 0L)
        require(info.pSwapchains.segment.reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0).address() == address.address()) {
            "Expected this FSR replacement in VkPresentInfoKHR"
        }
        val code = replacements.present.invokeExact(MemorySegment.ofAddress(queue.value), info.segment) as Int
        generator?.checkCallbacks()
        return code
    }

    public fun lastPresentCount(): ULong {
        state.requireOpen()
        return (replacements.count.invokeExact(address) as Long).toULong()
    }

    /** Call only when VK_EXT_hdr_metadata has been enabled. */
    public fun setHdrMetadata(metadata: NPointer<VkHdrMetadataEXT>) {
        state.requireOpen()
        require(metadata._address != 0L)
        val fn = checkNotNull(replacements.hdr) { "No vkSetHdrMetadataEXT replacement" }
        Arena.ofConfined().use { arena ->
            val one = arena.allocate(ADDRESS)
            one.set(ADDRESS, 0, address)
            fn.invokeExact(nativeDevice, 1, one, metadata.segment)
            Unit
        }
    }

    /** In-place resize or present-mode change. Release old image views and the generator first. */
    public fun recreate(info: NPointer<VkSwapchainCreateInfoKHR>): VkSwapchainKHR {
        state.requireOpen()
        check(generator == null) { "Close the active frame generator before resizing" }
        require(info._address != 0L && (info.oldSwapchain.value == 0L || info.oldSwapchain.value == address.address()))
        waitForPresents()
        Arena.ofConfined().use { arena ->
            val out = arena.allocate(ADDRESS)
            out.set(ADDRESS, 0, address)
            (replacements.create.invokeExact(nativeDevice, info.segment, MemorySegment.NULL, out, address) as Int)
                .checkVk("vkCreateSwapchainFFXAPI")
            val result = out.get(ADDRESS, 0).address()
            check(result != 0L) { "FSR returned a null swapchain after resize" }
            address = MemorySegment.ofAddress(result)
            current = VkSwapchainKHR.fromNativeData(device, result)
        }
        return current
    }

    internal override fun releaseSwapchain() {
        replacements.destroy.invokeExact(nativeDevice, address, MemorySegment.NULL, address)
    }
}
