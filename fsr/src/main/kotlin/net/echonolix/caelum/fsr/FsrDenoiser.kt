package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.enums.FfxApiConfigureDenoiserKey
import net.echonolix.caelum.fsr.enums.FfxApiConfigureDenoiserKey.FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS
import net.echonolix.caelum.fsr.enums.FfxApiDenoiserSignalFlags.FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.nio.file.Path

/** D3D12-only AMD FSR Ray Regeneration. The denoiser does not load SR or FG. */
public class FsrDenoiser internal constructor(private val runtime: FsrRuntime) : AutoCloseable {
    public val loaderPath: Path get() = runtime.loaderPath
    public val denoiserPath: Path get() = runtime.effectPath
    public val raw: FsrFunctions get() = runtime.raw

    /** Borrow a live device. Check [FsrDenoiserBackend.versions] before creating a context. */
    public fun d3d12(device: ComRef<*>): FsrDenoiserBackend = FsrDenoiserBackend(runtime.d3d12(device))

    override fun close(): Unit = runtime.close()

    public companion object {
        public fun load(loaderDll: Path): FsrDenoiser =
            FsrDenoiser(FsrRuntime.loadEffect(loaderDll, "denoiser", "denoiser.sha256"))
    }
}

public class FsrDenoiserBackend internal constructor(private val route: FsrD3D12Backend) {
    public fun versions(): List<FsrVersion> = FsrQueries(route).versions(FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER)

    private fun state(flags: UInt, versionId: ULong?): FsrEffectState {
        route.runtime.requireOpen()
        require(flags and 3u == flags) { "Unknown Ray Regeneration creation flags" }
        val available = versions()
        if (available.isEmpty()) throw FsrException("No Ray Regeneration provider", FsrApi.D3D12, 4u, null)
        val selected = versionId?.let { id ->
            requireNotNull(available.singleOrNull { it.id == id }) { "Ray Regeneration version $id is unavailable" }
        }
        return FsrEffectState(route, selected)
    }

    /** Estimate the memory required by one full-resolution indirect-specular signal. */
    public fun gpuMemoryUsage(
        maxRenderSize: FsrExtent, flags: UInt = 0u, versionId: ULong? = null,
    ): FsrMemoryUsage = state(flags, versionId).use { it.denoiserMemory(maxRenderSize, flags) }

    /** No checkerboarding. The SDK API version is embedded in this descriptor, not a separate chain node. */
    public fun createIndirectSpecular(
        maxRenderSize: FsrExtent, flags: UInt = 0u, versionId: ULong? = null,
    ): FsrDenoiserContext {
        val state = state(flags, versionId)
        try {
            val desc = FfxCreateContextDescDenoiser.allocate(state.scope) {
                this.maxRenderSize.write(maxRenderSize)
                this.flags = flags
                signalFlags = FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR.value.toUInt()
            }
            state.create(desc.header, route.descriptor(state.scope))
            return FsrDenoiserContext(route, state, state.providerVersion(), maxRenderSize, flags)
        } catch (failure: Throwable) {
            failure.closeAfterFailure(state)
            throw failure
        }
    }
}

private fun FsrEffectState.denoiserMemory(maxRenderSize: FsrExtent, flags: UInt): FsrMemoryUsage =
    Arena.ofConfined().use { arena ->
        val scope = arena.asAllocateScope()
        val result = FfxApiEffectMemoryUsage.allocate(scope)
        val query = FfxQueryDescDenoiserGetGPUMemoryUsage.allocate(scope) {
            device = backend.devicePointer(scope)
            this.maxRenderSize.write(maxRenderSize)
            this.flags = flags
            signalFlags = FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR.value.toUInt()
            gpuMemoryUsage = result.ptr()
        }
        if (live) query(query.header) else queryBeforeCreate(query.header)
        FsrMemoryUsage(result.totalUsageInBytes, result.aliasableUsageInBytes)
    }

/**
 * Borrowed render-resolution resources. Pass RGB indirect specular radiance without first-bounce
 * modulation and ray distance in A. Matrices contain four contiguous rows and multiply row vectors.
 * Use an unjittered projection. Input and output must be distinct. Alpha is preserved by the SDK.
 */
public class FsrDenoiserFrame(
    public val frameIndex: UInt,
    public val renderSize: FsrExtent,
    public val input: FsrResource,
    public val output: FsrResource,
    public val linearDepth: FsrResource,
    public val motionVectors: FsrResource,
    public val normals: FsrResource,
    public val specularAlbedo: FsrResource,
    public val diffuseAlbedo: FsrResource,
    public val view: FloatArray,
    public val projection: FloatArray,
    public val linearDepthMin: Float,
    public val linearDepthMax: Float,
    public val jitter: FsrJitter = ZERO_JITTER,
    public val cameraPositionDelta: FsrVec3 = ZERO,
    public val motionVectorScale: FsrVec3 = ONE,
    public val reset: Boolean = false,
    public val nonEncodedAlbedo: Boolean = true,
) {
    init {
        require(view.size == 16 && projection.size == 16) { "Expected 4x4 view and projection matrices" }
        require(linearDepthMin >= 0f && linearDepthMax.isFinite() && linearDepthMax > linearDepthMin) {
            "Expected ordered absolute depth bounds"
        }
        require(jitter.x.isFinite() && jitter.y.isFinite())
        require(!input.aliases(output) && !linearDepth.aliases(output) && !motionVectors.aliases(output) &&
            !normals.aliases(output) && !specularAlbedo.aliases(output) && !diffuseAlbedo.aliases(output)) {
            "Denoiser output must be separate from all read-only inputs"
        }
    }

    private companion object {
        val ZERO_JITTER = FsrJitter(0f, 0f)
        val ZERO = FsrVec3(0f, 0f, 0f)
        val ONE = FsrVec3(1f, 1f, 1f)
    }
}

/** Close after the application's fence has completed and before unloading the owner. */
public class FsrDenoiserContext internal constructor(
    private val backend: FsrD3D12Backend,
    private val state: FsrEffectState,
    public val providerVersion: FsrVersion,
    public val maxRenderSize: FsrExtent,
    public val flags: UInt,
) : AutoCloseable {
    private val signal = FfxDispatchDescDenoiserIndirectSpecular.allocate(state.scope).ptr()
    private val dispatch = FfxDispatchDescDenoiser.allocate(state.scope) { header.pNext = signal.header }.ptr()
    private val viewRows = dispatch.view.rows.segment.reinterpret(FfxApiMatrix4x4.layout.byteSize())
    private val projectionRows = dispatch.projection.rows.segment.reinterpret(FfxApiMatrix4x4.layout.byteSize())
    private var lastCommand: ComRef<*>? = null

    public fun image(resource: ComRef<*>, state: UInt = 4u, additionalUsage: UInt = 0u): FsrResource {
        this.state.requireOpen()
        return D3D12.bind(this, backend.device, resource, state, additionalUsage)
    }

    public fun gpuMemoryUsage(): FsrMemoryUsage {
        state.requireOpen()
        return state.denoiserMemory(maxRenderSize, flags)
    }

    public fun defaultValue(key: FfxApiConfigureDenoiserKey): Float {
        require(key != FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS) { "Use defaultDebugDepthBounds()" }
        return Arena.ofConfined().use { arena ->
            val out = arena.allocate(JAVA_FLOAT)
            queryDefault(key, out, arena)
            out.get(JAVA_FLOAT, 0)
        }
    }

    public fun defaultDebugDepthBounds(): ClosedFloatingPointRange<Float> = Arena.ofConfined().use { arena ->
        val bounds = FfxApiFloatBounds.allocate(arena.asAllocateScope())
        queryDefault(FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS, bounds.ptr().segment, arena)
        bounds.min..bounds.max
    }

    private fun queryDefault(key: FfxApiConfigureDenoiserKey, destination: MemorySegment, arena: Arena) {
        val desc = FfxQueryDescDenoiserGetDefaultKeyValue.allocate(arena.asAllocateScope()) {
            this.key = key.value.toULong()
            count = 1uL
            data = destination.pointer()
        }
        state.query(desc.header)
    }

    public fun configure(key: FfxApiConfigureDenoiserKey, value: Float) {
        require(key != FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS) { "Use configureDebugDepthBounds()" }
        require(value.isFinite())
        Arena.ofConfined().use { arena ->
            val data = arena.allocate(JAVA_FLOAT)
            data.set(JAVA_FLOAT, 0, value)
            configure(key, data, arena)
        }
    }

    public fun configureDebugDepthBounds(min: Float, max: Float) {
        require(min >= 0f && max.isFinite() && max > min)
        Arena.ofConfined().use { arena ->
            val bounds = FfxApiFloatBounds.allocate(arena.asAllocateScope()) {
                this.min = min
                this.max = max
            }
            configure(FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS, bounds.ptr().segment, arena)
        }
    }

    private fun configure(key: FfxApiConfigureDenoiserKey, input: MemorySegment, arena: Arena) {
        val desc = FfxConfigureDescDenoiserKeyValue.allocate(arena.asAllocateScope()) {
            this.key = key.value.toULong()
            count = 1uL
            data = input.pointer()
        }
        state.configure(desc.header)
    }

    /** Records commands only. Supply barriers, submit and synchronize before reusing GPU resources. */
    public fun dispatch(commandList: ComRef<*>, frame: FsrDenoiserFrame) {
        state.requireOpen()
        require(frame.renderSize.fitsIn(maxRenderSize)) { "Render size exceeds denoiser capacity" }
        commandList.accessAddress { command ->
            if (lastCommand !== commandList) {
                require(D3D12.commandPattern.matches(commandList.type.name)) { "Expected ID3D12GraphicsCommandList" }
                D3D12.checkOwner(backend.device, commandList)
                lastCommand = commandList
            }
            dispatch.commandList = command.pointer()
            frame.linearDepth.write(this, dispatch.linearDepth, frame.renderSize)
            frame.motionVectors.write(this, dispatch.motionVectors, frame.renderSize)
            frame.normals.write(this, dispatch.normals, frame.renderSize)
            frame.specularAlbedo.write(this, dispatch.specularAlbedo, frame.renderSize)
            frame.diffuseAlbedo.write(this, dispatch.diffuseAlbedo, frame.renderSize)
            frame.input.write(this, signal.signal.input, frame.renderSize)
            frame.output.write(this, signal.signal.output, frame.renderSize, output = true)
            dispatch.motionVectorScale.set(frame.motionVectorScale)
            dispatch.jitterOffsets.x = frame.jitter.x
            dispatch.jitterOffsets.y = frame.jitter.y
            dispatch.cameraPositionDelta.set(frame.cameraPositionDelta)
            MemorySegment.copy(frame.view, 0, viewRows, JAVA_FLOAT, 0, 16)
            MemorySegment.copy(frame.projection, 0, projectionRows, JAVA_FLOAT, 0, 16)
            dispatch.linearDepthBounds.min = frame.linearDepthMin
            dispatch.linearDepthBounds.max = frame.linearDepthMax
            dispatch.renderSize.write(frame.renderSize)
            dispatch.frameIndex = frame.frameIndex
            dispatch.flags = (if (frame.reset) 1u else 0u) or (if (frame.nonEncodedAlbedo) 2u else 0u)
            state.dispatch(dispatch.header)
        }
    }

    private fun NPointer<FfxApiFloatCoords3D>.set(value: FsrVec3) {
        x = value.x
        y = value.y
        z = value.z
    }

    override fun close(): Unit = state.close()
}
