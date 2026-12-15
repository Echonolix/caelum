package net.echonolix.caelum.fsr

import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

/** A replacement swapchain, exclusively owned by the creating thread. */
public abstract class FsrSwapchain internal constructor(
    internal val backend: FsrGenerationBackend,
    internal val state: FsrEffectState,
) : AutoCloseable {
    internal abstract val address: MemorySegment
    internal abstract fun releaseSwapchain()
    private val dx = state.runtime.api == FsrApi.D3D12
    private val drain = if (dx) FfxDispatchDescFrameGenerationSwapChainWaitForPresentsDX12.allocate(state.scope).header
        else FfxDispatchDescFrameGenerationSwapChainWaitForPresentsVK.allocate(state.scope).header
    private val uiD3D12 = if (dx) FfxConfigureDescFrameGenerationSwapChainRegisterUiResourceDX12.allocate(state.scope) else null
    private val uiVulkan = if (dx) null else FfxConfigureDescFrameGenerationSwapChainRegisterUiResourceVK.allocate(state.scope)
    private val empty = FfxApiResource.allocate(state.scope)
    internal var generator: FsrFrameGenerator? = null
        private set

    public val providerVersion: FsrVersion get() = state.providerVersion()

    /** Create one FG context at a time. Close it before changing the output size. */
    public fun createFrameGeneration(
        maxRenderSize: FsrExtent, displaySize: FsrExtent, backBufferFormat: UInt, flags: UInt = 0u,
        hudlessFormat: UInt? = null, versionId: ULong? = null, presentCallback: FsrPresentCallback? = null,
    ): FsrFrameGenerator {
        state.requireOpen()
        check(generator == null) { "Close the previous FG context before re-creating it" }
        require(backBufferFormat != 0u && hudlessFormat != 0u) { "Unknown FSR swapchain or HUD-less format" }
        val effect = backend.state(versionId, swapchain = false)
        try {
            val desc = FfxCreateContextDescFrameGeneration.allocate(effect.scope) {
                this.flags = flags
                this.displaySize.write(displaySize)
                this.maxRenderSize.write(maxRenderSize)
                this.backBufferFormat = backBufferFormat
            }
            val api = FfxCreateContextDescFrameGenerationVersion.allocate(effect.scope)
            val device = backend.route.descriptor(effect.scope)
            if (hudlessFormat == null) {
                effect.create(desc.header, api.header, listOf(device))
            } else {
                val hudless = FfxCreateContextDescFrameGenerationHudless.allocate(effect.scope) {
                    hudlessBackBufferFormat = hudlessFormat
                }
                effect.create(desc.header, api.header, listOf(device, hudless.header))
            }
            return FsrFrameGenerator(this, effect, effect.providerVersion(), maxRenderSize, displaySize,
                flags, hudlessFormat, presentCallback).also { generator = it }
        } catch (failure: Throwable) {
            failure.closeAfterFailure(effect)
            throw failure
        }
    }

    internal fun released() {
        generator = null
    }

    public fun waitForPresents() {
        state.dispatch(drain)
    }

    internal fun registerUi(owner: FsrFrameGenerator, ui: FsrResource?, flags: UInt) {
        require(owner === generator)
        val out = uiD3D12?.uiResource ?: checkNotNull(uiVulkan).uiResource
        if (ui == null) {
            out.resource = empty.resource
            out.description = empty.description
            out.state = 0u
        } else {
            ui.write(owner, out, owner.displaySize)
        }
        if (uiD3D12 != null) {
            uiD3D12.flags = flags
            state.configure(uiD3D12.header)
        } else {
            checkNotNull(uiVulkan).flags = flags
            state.configure(uiVulkan.header)
        }
    }

    /** Key 0 accepts FfxWaitCallbackFunc. Key 2 takes FfxApiSwapchainFramePacingTuning*. */
    public fun configure(key: ULong, value: ULong = 0uL, ptr: MemorySegment = MemorySegment.NULL) {
        state.requireOpen()
        Arena.ofConfined().use { arena ->
            val scope = arena.asAllocateScope()
            val header = if (dx) FfxConfigureDescFrameGenerationSwapChainKeyValueDX12.allocate(scope) {
                this.key = key
                u64 = value
                this.ptr = ptr.pointer()
            }.header else FfxConfigureDescFrameGenerationSwapChainKeyValueVK.allocate(scope) {
                this.key = key
                u64 = value
                this.ptr = ptr.pointer()
            }.header
            state.configure(header)
        }
    }

    public fun gpuMemoryUsage(): FsrMemoryUsage = Arena.ofConfined().use { arena ->
        state.requireOpen()
        val scope = arena.asAllocateScope()
        val usage = FfxApiEffectMemoryUsage.allocate(scope)
        val query = if (dx) FfxQueryFrameGenerationSwapChainGetGPUMemoryUsageDX12.allocate(scope) {
            gpuMemoryUsageFrameGenerationSwapchain = usage.ptr()
        }.header else FfxQueryFrameGenerationSwapChainGetGPUMemoryUsageVK.allocate(scope) {
            gpuMemoryUsageFrameGenerationSwapchain = usage.ptr()
        }.header
        state.query(query)
        FsrMemoryUsage(usage.totalUsageInBytes, usage.aliasableUsageInBytes)
    }

    override fun close() {
        if (!state.arena.scope().isAlive) return
        state.runtime.requireOpen()
        check(generator == null) { "Disable and close the active frame generator before its swapchain" }
        if (state.live) {
            waitForPresents()
            state.destroy()
        }
        releaseSwapchain()
        state.close()
    }
}
