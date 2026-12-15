package net.echonolix.caelum.fsr

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComPtr
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.vulkan.handles.VkDevice
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS

/** A device-specific route to the loader. The caller retains the device and all its children. */
public sealed class FsrBackend<C : FsrContext> protected constructor(public val runtime: FsrRuntime) {
    internal abstract fun devicePointer(scope: AllocateScope): NPointer<*>
    internal abstract fun descriptor(scope: AllocateScope): NPointer<FfxApiHeader>
    internal abstract fun wrap(state: FsrState, version: FsrVersion): C
    internal open fun <T> withDevice(action: () -> T): T = action()

    public fun versions(): List<FsrVersion> {
        runtime.requireOpen()
        return FsrQueries(this).versions()
    }

    private fun select(versionId: ULong?): FsrVersion? {
        runtime.requireOpen()
        if (versionId == null) return null
        return requireNotNull(versions().singleOrNull { it.id == versionId }) {
            "FSR version $versionId is unavailable on this ${runtime.api} device"
        }
    }

    private fun queries(versionId: ULong?): FsrQueries = FsrQueries(this, provider = select(versionId))

    public fun renderSize(
        display: FsrExtent, quality: FsrQuality = FsrQuality.QUALITY, versionId: ULong? = null,
    ): FsrExtent = queries(versionId).renderSize(display, quality)

    public fun upscaleRatio(quality: FsrQuality, versionId: ULong? = null): Float = queries(versionId).ratio(quality)

    public fun jitterPhaseCount(renderWidth: Int, displayWidth: Int, versionId: ULong? = null): Int =
        queries(versionId).phaseCount(renderWidth, displayWidth)

    public fun jitterOffset(index: Int, phaseCount: Int, versionId: ULong? = null): FsrJitter =
        queries(versionId).offset(index, phaseCount)

    public fun resourceRequirements(versionId: ULong? = null): FsrResourceRequirements =
        queries(versionId).requirements()

    public fun gpuMemoryUsage(
        maxRenderSize: FsrExtent, maxUpscaleSize: FsrExtent, flags: UInt = 1u, versionId: ULong? = null,
    ): FsrMemoryUsage = queries(versionId).memoryV2(maxRenderSize, maxUpscaleSize, flags)

    internal fun link(head: NPointer<FfxApiHeader>, scope: AllocateScope, selected: FsrVersion?, hasDevice: Boolean) {
        val nodes = mutableListOf(head)
        if (selected != null) nodes += FfxOverrideVersion.allocate(scope) { versionId = selected.id }.header
        if (!hasDevice) nodes += descriptor(scope)
        if (head.type == FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE) {
            nodes += FfxCreateContextDescUpscaleVersion.allocate(scope).header
        }
        chain(runtime.api, nodes)
    }

    /** Creates one SR context. The default flag declares linear HDR input. */
    public fun create(
        maxRenderSize: FsrExtent,
        maxUpscaleSize: FsrExtent,
        flags: UInt = 1u,
        versionId: ULong? = null,
        onMessage: FsrMessageCallback? = null,
        allocator: FsrAllocator? = null,
    ): C {
        val selected = select(versionId)
        val state = FsrState(this, maxRenderSize, maxUpscaleSize, flags)
        try {
            val scope = state.arena.asAllocateScope()
            state.callbacks.install(onMessage, allocator, scope)
            val desc = FfxCreateContextDescUpscale.allocate(scope) {
                this.flags = flags
                this.maxRenderSize.write(maxRenderSize)
                this.maxUpscaleSize.write(maxUpscaleSize)
                fpMessage = state.callbacks.message.pointer()
            }
            link(desc.header, scope, selected, hasDevice = false)
            val status = withDevice {
                runtime.raw.ffxCreateContext(state.cell, desc.header.segment, state.callbacks.memory)
            }
            runtime.checkResult("ffxCreateContext", status, selected)
            check(state.cell.get(ADDRESS, 0).address() != 0L) { "FSR reported success without creating a context" }
            state.live = true
            runtime.acquired()
            state.callbacks.checkFailure()
            val actual = FsrQueries(this, state.cell).providerVersion()
            check(selected == null || actual.id == selected.id) { "Requested $selected, but FSR created $actual" }
            return wrap(state, actual)
        } catch (failure: Throwable) {
            failure.closeAfterFailure(state)
            throw failure
        }
    }
}

public class FsrD3D12Backend internal constructor(
    runtime: FsrRuntime, public val device: ComRef<*>,
) : FsrBackend<FsrD3D12Context>(runtime) {
    init {
        require(device.type.name.matches(Regex("ID3D12Device[0-9]*"))) { "Expected ID3D12Device" }
    }

    internal override fun <T> withDevice(action: () -> T): T =
        if (device is ComPtr<*>) device.withAddress { action() } else action()

    internal override fun devicePointer(scope: AllocateScope): NPointer<*> = device.segment.pointer()

    internal override fun descriptor(scope: AllocateScope): NPointer<FfxApiHeader> =
        FfxCreateBackendDX12Desc.allocate(scope) { device = devicePointer(scope) }.header

    internal override fun wrap(state: FsrState, version: FsrVersion): FsrD3D12Context =
        FsrD3D12Context(this, state, version)
}

public class FsrVulkanBackend internal constructor(
    runtime: FsrRuntime, public val device: VkDevice, public val getDeviceProcAddr: MemorySegment,
) : FsrBackend<FsrVulkanContext>(runtime) {
    init {
        require(device.value != 0L && device.physicalDevice.value != 0L)
        require(getDeviceProcAddr.isNative && getDeviceProcAddr.address() != 0L) { "Expected vkGetDeviceProcAddr" }
    }

    private fun NPointer<VkDeviceContext>.writeDevice() {
        check(getDeviceProcAddr.scope().isAlive) { "vkGetDeviceProcAddr scope is closed" }
        vkDevice = MemorySegment.ofAddress(device.value).pointer()
        vkPhysicalDevice = MemorySegment.ofAddress(device.physicalDevice.value).pointer()
        vkDeviceProcAddr = getDeviceProcAddr.pointer()
    }

    internal override fun devicePointer(scope: AllocateScope): NPointer<*> =
        VkDeviceContext.allocate(scope) { writeDevice() }.ptr()

    internal override fun descriptor(scope: AllocateScope): NPointer<FfxApiHeader> =
        FfxCreateBackendVKDesc.allocate(scope) { deviceContext.writeDevice() }.header

    internal override fun wrap(state: FsrState, version: FsrVersion): FsrVulkanContext =
        FsrVulkanContext(this, state, version)
}

internal class FsrState(
    val backend: FsrBackend<*>,
    val maxRenderSize: FsrExtent,
    val maxUpscaleSize: FsrExtent,
    val flags: UInt,
) : AutoCloseable {
    val arena: Arena = Arena.ofConfined()
    val cell: MemorySegment = arena.allocate(ADDRESS)
    val callbacks = FsrCallbacks()
    var live = false

    override fun close() {
        if (!arena.scope().isAlive) return
        val runtime = backend.runtime
        runtime.requireOpen()
        if (live) {
            val status = backend.withDevice { runtime.raw.ffxDestroyContext(cell, callbacks.memory) }
            runtime.checkResult("ffxDestroyContext", status)
            live = false
            runtime.released()
        }
        arena.close()
        callbacks.close()
    }
}
