package net.echonolix.caelum.fsr

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.vulkan.handles.VkDevice
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.nio.file.Path

/** An independent loader/effect pair. SR and Anti-Lag are both optional. */
public class FsrFrameGeneration internal constructor(private val runtime: FsrRuntime) : AutoCloseable {
    public val loaderPath: Path get() = runtime.loaderPath
    public val frameGenerationPath: Path get() = runtime.effectPath
    public val api: FsrApi get() = runtime.api
    public val raw: FsrFunctions get() = runtime.raw

    public fun d3d12(device: ComRef<*>): FsrD3D12GenerationBackend =
        FsrD3D12GenerationBackend(runtime.d3d12(device))

    public fun vulkan(device: VkDevice, getDeviceProcAddr: MemorySegment): FsrVulkanGenerationBackend =
        FsrVulkanGenerationBackend(runtime.vulkan(device, getDeviceProcAddr))

    override fun close(): Unit = runtime.close()

    public companion object {
        public fun load(loaderDll: Path): FsrFrameGeneration =
            FsrFrameGeneration(FsrRuntime.loadEffect(loaderDll, "framegeneration", "framegeneration.sha256"))
    }
}

public sealed class FsrGenerationBackend protected constructor(
    internal val route: FsrBackend<*>, private val swapchainTag: ULong,
) {
    public fun versions(): List<FsrVersion> = FsrQueries(route).versions(FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION)

    public fun swapchainVersions(): List<FsrVersion> = FsrQueries(route).versions(swapchainTag)

    internal fun state(versionId: ULong?, swapchain: Boolean): FsrEffectState {
        route.runtime.requireOpen()
        val provider = versionId?.let { id ->
            val available = if (swapchain) swapchainVersions() else versions()
            requireNotNull(available.singleOrNull { it.id == id }) { "Unavailable FSR provider $id on " + route.runtime.api }
        }
        return FsrEffectState(route, provider)
    }

    /** Query without creating an FG context. Formats are FfxApiSurfaceFormat values. */
    public fun gpuMemoryUsage(
        maxRenderSize: FsrExtent, displaySize: FsrExtent, backBufferFormat: UInt, flags: UInt = 0u,
        dispatchFlags: UInt = 0u, hudlessFormat: UInt = 0u, versionId: ULong? = null,
    ): FsrMemoryUsage = state(versionId, swapchain = false).use { state ->
        val result = FfxApiEffectMemoryUsage.allocate(state.scope)
        val query = FfxQueryDescFrameGenerationGetGPUMemoryUsageV2.allocate(state.scope) {
            device = route.devicePointer(state.scope)
            this.maxRenderSize.write(maxRenderSize)
            this.displaySize.write(displaySize)
            createFlags = flags
            this.dispatchFlags = dispatchFlags
            this.backBufferFormat = backBufferFormat
            hudlessBackBufferFormat = hudlessFormat
            gpuMemoryUsageFrameGeneration = result.ptr()
        }
        state.queryBeforeCreate(query.header)
        FsrMemoryUsage(result.totalUsageInBytes, result.aliasableUsageInBytes)
    }
}

/** The native cell stays valid until callbacks have drained and destruction has succeeded. */
internal class FsrEffectState(
    val backend: FsrBackend<*>,
    private val requested: FsrVersion?,
) : AutoCloseable {
    val runtime = backend.runtime
    val arena: Arena = Arena.ofShared()
    val scope: AllocateScope = arena.asAllocateScope()
    val cell: MemorySegment = arena.allocate(ADDRESS)
    var live = false
        private set

    fun requireOpen() {
        runtime.requireOpen()
        check(live) { "FSR effect is closed" }
    }

    fun create(head: NPointer<FfxApiHeader>, next: NPointer<FfxApiHeader>, extensions: List<NPointer<FfxApiHeader>> = emptyList()) {
        val nodes = mutableListOf(head, next)
        nodes.addAll(extensions)
        if (requested != null) nodes += FfxOverrideVersion.allocate(scope) { versionId = requested.id }.header
        chain(runtime.api, nodes)
        val result = backend.withDevice { runtime.raw.ffxCreateContext(cell, head.segment) }
        runtime.checkResult("ffxCreateContext(0x" + head.type.toString(16) + ")", result, requested)
        check(cell.get(ADDRESS, 0).address() != 0L) { "FSR created a null effect context" }
        runtime.acquired()
        live = true
    }

    fun providerVersion(): FsrVersion {
        requireOpen()
        val active = FsrQueries(backend, cell).providerVersion()
        check(requested == null || requested.id == active.id) { "Requested $requested, got $active" }
        return active
    }

    fun queryBeforeCreate(header: NPointer<FfxApiHeader>) {
        backend.link(header, scope, requested, hasDevice = true)
        val result = backend.withDevice { runtime.raw.ffxQuery(MemorySegment.NULL, header.segment) }
        runtime.checkResult("ffxQuery(0x" + header.type.toString(16) + ")", result, requested)
    }

    fun query(header: NPointer<FfxApiHeader>) {
        requireOpen()
        val result = backend.withDevice { runtime.raw.ffxQuery(cell, header.segment) }
        runtime.checkResult("ffxQuery(0x" + header.type.toString(16) + ")", result, requested)
    }

    fun configure(header: NPointer<FfxApiHeader>) {
        requireOpen()
        val result = backend.withDevice { runtime.raw.ffxConfigure(cell, header.segment) }
        if (result != 0u) runtime.checkResult("ffxConfigure(0x" + header.type.toString(16) + ")", result, requested)
    }

    fun dispatch(header: NPointer<FfxApiHeader>) {
        requireOpen()
        val result = backend.withDevice { runtime.raw.ffxDispatch(cell, header.segment) }
        if (result != 0u) runtime.checkResult("ffxDispatch(0x" + header.type.toString(16) + ")", result, requested)
    }

    fun destroy() {
        if (!live) return
        requireOpen()
        val result = backend.withDevice { runtime.raw.ffxDestroyContext(cell) }
        runtime.checkResult("ffxDestroyContext", result, requested)
        live = false
        runtime.released()
    }

    override fun close() {
        destroy()
        if (arena.scope().isAlive) arena.close()
    }
}
