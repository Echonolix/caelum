package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.nullptr
import net.echonolix.caelum.vulkan.VK_AMD_ANTI_LAG_EXTENSION_NAME
import net.echonolix.caelum.vulkan.antiLagUpdateAMD
import net.echonolix.caelum.vulkan.enums.VkAntiLagModeAMD
import net.echonolix.caelum.vulkan.enums.VkAntiLagStageAMD
import net.echonolix.caelum.vulkan.getPhysicalDeviceFeatures2
import net.echonolix.caelum.vulkan.handles.VkDevice
import net.echonolix.caelum.vulkan.handles.VkPhysicalDevice
import net.echonolix.caelum.vulkan.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Path

public class FsrAntiLagException internal constructor(
    public val hresult: Int, public val operation: String,
) : IllegalStateException("$operation returned HRESULT 0x" + hresult.toUInt().toString(16))

internal class AntiLagBridge(lookup: SymbolLookup) {
    private fun bind(lookup: SymbolLookup, name: String, vararg parameters: ValueLayout): MethodHandle =
        Linker.nativeLinker().downcallHandle(
            lookup.find("caelum_antilag2_$name").orElseThrow(), FunctionDescriptor.of(JAVA_INT, *parameters),
        )

    init {
        val abi = bind(lookup, "abi").invokeExact() as Int
        require(abi == 1) { "Unsupported Caelum Anti-Lag 2 bridge ABI $abi" }
    }

    val create = bind(lookup, "create", ADDRESS, ADDRESS)
    val update = bind(lookup, "update", ADDRESS, JAVA_INT, JAVA_INT)
    val end = bind(lookup, "end", ADDRESS, ADDRESS)
    val detach = bind(lookup, "detach", ADDRESS)
    val destroy = bind(lookup, "destroy", ADDRESS, ADDRESS)
}

private fun Int.checked(operation: String): Int {
    if (this < 0) throw FsrAntiLagException(this, operation)
    return this
}

/**
 * Borrow the D3D12 device until [close]. With FSR FG, drain the replacement chain and
 * [detachSwapchain] before releasing/replacing it. No FSR loader or AMD effect is required.
 */
public class FsrAntiLagD3D12 private constructor(
    private val arena: Arena,
    private val calls: AntiLagBridge,
    private val context: MemorySegment,
    private val count: MemorySegment,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var lastInput = -1L
    private var lastEnd = -1L

    /** Native ULONG from DeInitialize. Null until a successful close. */
    public var remainingReferences: UInt? = null
        private set

    private fun requireOpen() {
        check(Thread.currentThread() === owner && arena.scope().isAlive) { "Closed or wrong-thread Anti-Lag 2 context" }
    }

    /** Call once immediately before polling input, including frames when the option is disabled. */
    public fun update(frameId: Long, enabled: Boolean = true, maxFps: UInt = 0u): Int {
        requireOpen()
        require(frameId > lastInput) { "Anti-Lag 2 frame IDs must increase" }
        val result = calls.update.invokeExact(context, if (enabled) 1 else 0, maxFps.toInt()) as Int
        result.checked("AntiLag2DX12::Update")
        lastInput = frameId
        return result
    }

    /** FG only. Call after submitting game rendering and before the replacement's Present. */
    public fun markEndOfFrameRendering(frameId: Long, swapchain: ComRef<*>): Int {
        requireOpen()
        require(frameId == lastInput && frameId > lastEnd) { "Missing input or duplicate end marker for $frameId" }
        require(swapchain.type.name.matches(SWAP_CHAIN)) { "Expected an IDXGISwapChain" }
        val status = swapchain.accessAddress { chain -> calls.end.invokeExact(context, chain) as Int }
        status.checked("IDXGISwapChain::SetPrivateData / AntiLag2DX12::MarkEndOfFrameRendering")
        lastEnd = frameId
        return status
    }

    /** The bridge releases the one reference retained by the first successful FG attachment. */
    public fun detachSwapchain() {
        requireOpen()
        (calls.detach.invokeExact(context) as Int).checked("IDXGISwapChain::SetPrivateData(clear)")
    }

    override fun close() {
        if (!arena.scope().isAlive) return
        requireOpen()
        (calls.destroy.invokeExact(context, count) as Int).checked("AntiLag2DX12::DeInitialize")
        remainingReferences = count.get(JAVA_INT, 0).toUInt()
        arena.close()
    }

    public companion object {
        private val SWAP_CHAIN = Regex("IDXGISwapChain[0-9]*")

        /** Initialize succeeds only on S_OK. A missing AMD D3D12 driver typically returns E_HANDLE. */
        public fun open(bridge: Path, device: ComRef<*>): FsrAntiLagD3D12 {
            require(device.type.name.matches(Regex("ID3D12Device[0-9]*"))) { "Expected an ID3D12Device" }
            val arena = Arena.ofConfined()
            try {
                val calls = AntiLagBridge(SymbolLookup.libraryLookup(bridge.toRealPath(), arena))
                val out = arena.allocate(ADDRESS)
                val count = arena.allocate(JAVA_INT)
                val hr = device.accessAddress { address -> calls.create.invokeExact(address, out) as Int }
                if (hr != 0) throw FsrAntiLagException(hr, "AntiLag2DX12::Initialize")
                val context = out.get(ADDRESS, 0)
                check(context.address() != 0L) { "Anti-Lag 2 bridge returned a null context on S_OK" }
                return FsrAntiLagD3D12(arena, calls, context, count)
            } catch (failure: Throwable) {
                failure.closeAfterFailure(arena)
                throw failure
            }
        }
    }
}

/**
 * VK_AMD_anti_lag borrows an already-enabled VkDevice. Enable both the extension and the
 * VkPhysicalDeviceAntiLagFeaturesAMD feature at device creation. All calls are owner-thread only.
 */
public class FsrAntiLagVulkan internal constructor(
    private val send: (NPointer<VkAntiLagDataAMD>) -> Unit,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private val arena = Arena.ofConfined()
    private val presentation = VkAntiLagPresentationInfoAMD.allocate(arena.asAllocateScope())
    private val data = VkAntiLagDataAMD.allocate(arena.asAllocateScope()) { pPresentationInfo = presentation.ptr() }
    private var lastInput = -1L
    private var pending = false

    private fun requireOpen() {
        check(Thread.currentThread() === owner && arena.scope().isAlive) { "Closed or wrong-thread VK_AMD_anti_lag" }
    }

    /** Immediately before input, set a non-negative, strictly increasing render frame ID. */
    public fun input(frameId: Long, enabled: Boolean = true, maxFps: UInt = 0u) {
        requireOpen()
        check(!pending) { "Missing Anti-Lag presentation marker for $lastInput" }
        require(frameId > lastInput) { "Anti-Lag frame IDs must increase" }
        data.mode = if (enabled) VkAntiLagModeAMD.ON_AMD else VkAntiLagModeAMD.OFF_AMD
        data.maxFPS = maxFps
        presentation.stage = VkAntiLagStageAMD.INPUT_AMD
        presentation.frameIndex = frameId.toULong()
        send(data.ptr())
        lastInput = frameId
        pending = true
    }

    /** Call immediately before vkQueuePresentKHR, with the same ID as [input]. */
    public fun present(frameId: Long) {
        requireOpen()
        require(pending && frameId == lastInput) { "Missing or mismatched input marker for $frameId" }
        presentation.stage = VkAntiLagStageAMD.PRESENT_AMD
        send(data.ptr())
        pending = false
    }

    /** Disable without inventing a present marker. A missing pair is still reported. */
    override fun close() {
        if (!arena.scope().isAlive) return
        requireOpen()
        try {
            if (lastInput >= 0) {
                data.mode = VkAntiLagModeAMD.OFF_AMD
                data.maxFPS = 0u
                data.pPresentationInfo = nullptr()
                send(data.ptr())
            }
            check(!pending) { "Missing Anti-Lag presentation marker for $lastInput" }
        } finally {
            arena.close()
        }
    }

    public companion object {
        /** Query the feature via vkGetPhysicalDeviceFeatures2 only after extension discovery. */
        public fun supports(physicalDevice: VkPhysicalDevice, availableExtensions: Set<String>): Boolean {
            if (VK_AMD_ANTI_LAG_EXTENSION_NAME !in availableExtensions) return false
            return Arena.ofConfined().use { arena ->
                val feature = VkPhysicalDeviceAntiLagFeaturesAMD.allocate(arena.asAllocateScope())
                val features = VkPhysicalDeviceFeatures2.allocate(arena.asAllocateScope()) { pNext = feature.ptr() }
                physicalDevice.getPhysicalDeviceFeatures2(features.ptr())
                feature.antiLag == 1u
            }
        }

        public fun open(device: VkDevice, extensionEnabled: Boolean, featureEnabled: Boolean): FsrAntiLagVulkan {
            require(extensionEnabled && featureEnabled && device.value != 0L) {
                "VK_AMD_anti_lag and VkPhysicalDeviceAntiLagFeaturesAMD.antiLag must both be enabled"
            }
            return FsrAntiLagVulkan { device.antiLagUpdateAMD(it) }
        }
    }
}
