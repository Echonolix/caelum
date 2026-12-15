package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.directx.DirectXVersion
import net.echonolix.caelum.directx.api.DirectXApiCatalog
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS

public class FsrD3D12GenerationBackend internal constructor(
    private val d3d: FsrD3D12Backend,
) : FsrGenerationBackend(d3d, FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_FOR_HWND_DX12) {
    private val profile = DirectXApiCatalog.profile(DirectXVersion.DIRECT3D_12)
    private val type = profile.catalogs.firstNotNullOf { it.interfaceDeclaration("IDXGISwapChain4") }.let {
        ComInterface<IUnknown>(it.name, Guid.parse(checkNotNull(it.iid)), it.vtableSize)
    }

    /** Borrows the HWND, DXGI factory and ID3D12CommandQueue. The returned object adopts the output reference. */
    public fun createSwapchainForHwnd(
        factory: ComRef<*>, gameQueue: ComRef<*>, hwnd: MemorySegment, desc: MemorySegment,
        fullscreenDesc: MemorySegment = MemorySegment.NULL, versionId: ULong? = null,
    ): FsrD3D12Swapchain {
        require(hwnd.isNative && hwnd.address() != 0L) { "Expected a live HWND" }
        checkRecord(desc, "DXGI_SWAP_CHAIN_DESC1")
        if (fullscreenDesc.address() != 0L) checkRecord(fullscreenDesc, "DXGI_SWAP_CHAIN_FULLSCREEN_DESC")
        return create(factory, gameQueue, versionId) { state, out, dxgi, queue ->
            FfxCreateContextDescFrameGenerationSwapChainForHwndDX12.allocate(state.scope) {
                swapchain = NPointer(out.address())
                this.hwnd = hwnd.pointer()
                this.desc = desc.pointer()
                this.fullscreenDesc = fullscreenDesc.pointer()
                dxgiFactory = dxgi.pointer()
                this.gameQueue = queue.pointer()
            }.header
        }
    }

    /** The legacy DXGI_SWAP_CHAIN_DESC path. Prefer [createSwapchainForHwnd] for new windows. */
    public fun createSwapchain(
        factory: ComRef<*>, gameQueue: ComRef<*>, desc: MemorySegment, versionId: ULong? = null,
    ): FsrD3D12Swapchain {
        checkRecord(desc, "DXGI_SWAP_CHAIN_DESC")
        return create(factory, gameQueue, versionId) { state, out, dxgi, queue ->
            FfxCreateContextDescFrameGenerationSwapChainNewDX12.allocate(state.scope) {
                swapchain = NPointer(out.address())
                this.desc = desc.pointer()
                dxgiFactory = dxgi.pointer()
                this.gameQueue = queue.pointer()
            }.header
        }
    }

    private fun checkRecord(segment: MemorySegment, name: String) {
        val layout = profile.types.layout(name)
        require(segment.isNative && segment.scope().isAlive && segment.isAccessibleBy(Thread.currentThread()) &&
            segment.address() != 0L && segment.byteSize() >= layout.byteSize() && segment.address() % layout.byteAlignment() == 0L) {
            "Expected a complete native $name"
        }
    }

    private fun create(
        factory: ComRef<*>, queue: ComRef<*>, versionId: ULong?,
        describe: (FsrEffectState, MemorySegment, MemorySegment, MemorySegment) -> NPointer<FfxApiHeader>,
    ): FsrD3D12Swapchain {
        require(factory.type.name.matches(Regex("IDXGIFactory[0-9]*"))) { "Expected IDXGIFactory" }
        require(queue.type.name.matches(Regex("ID3D12CommandQueue[0-9]*"))) { "Expected ID3D12CommandQueue" }
        val state = state(versionId, swapchain = true)
        var owned: ComPtr<IUnknown>? = null
        try {
            val slot = state.arena.allocate(ADDRESS)
            queue.accessAddress { command ->
                D3D12.checkOwner(d3d.device, queue)
                factory.accessAddress { dxgi ->
                    val head = describe(state, slot, dxgi, command)
                    val version = FfxCreateContextDescFrameGenerationSwapChainVersionDX12.allocate(state.scope)
                    state.create(head, version.header)
                }
            }
            owned = ComPtr.adopt(slot.get(ADDRESS, 0), type)
            return FsrD3D12Swapchain(this, state, owned)
        } catch (failure: Throwable) {
            failure.closeAfterFailure(state)
            if (owned != null) failure.closeAfterFailure(owned)
            throw failure
        }
    }
}

public class FsrD3D12Swapchain internal constructor(
    backend: FsrD3D12GenerationBackend, state: FsrEffectState,
    /** Borrow this IDXGISwapChain4 for Present, ResizeBuffers and GetBuffer. Only this wrapper should close it. */
    public val swapchain: ComPtr<IUnknown>,
) : FsrSwapchain(backend, state) {
    internal override val address: MemorySegment get() = swapchain.segment

    internal override fun releaseSwapchain(): Unit = swapchain.close()
}
