package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.handles.*
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkDevice
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS

internal class SessionState(
    val runtime: DlssRuntime,
    val backend: String,
    val kind: DlssFeatureKind,
    val handle: DlssSessionHandle,
    val table: DlssParametersHandle,
    val capabilities: DlssCapabilities,
    val initResult: UInt,
    val cleanup: Cleanup,
)

public abstract class DlssSession internal constructor(internal val state: SessionState) : AutoCloseable {
    public val capabilities: DlssCapabilities get() = state.capabilities
    public val kind: DlssFeatureKind get() = state.kind
    private val helper = if (kind == DlssFeatureKind.RAY_RECONSTRUCTION) "DLSSD" else "DLSS"
    public val initResult: UInt get() = state.initResult
    private val raw = state.runtime.raw
    private var features = 0
    private var closed = false

    internal fun checkOpen() {
        state.runtime.checkOpen()
        check(!closed) { "DLSS session is closed" }
    }

    public fun optimalSettings(
        outputWidth: Int,
        outputHeight: Int,
        quality: DlssQuality = DlssQuality.QUALITY,
    ): DlssSettings {
        checkOpen()
        check(capabilities.available) { "$kind unavailable on ${state.backend} $capabilities" }
        require(outputWidth > 0 && outputHeight > 0)
        return Arena.ofConfined().use { scope ->
            val output = scope.allocate(CdlSettings.layout)
            val q = NPointer<CdlSettings>(output.address())
            q.outputWidth = outputWidth.toUInt()
            q.outputHeight = outputHeight.toUInt()
            q.quality = quality.value
            raw.checked("${state.backend} NGX_${helper}_GET_OPTIMAL_SETTINGS", raw.optimalSettings(state.handle, state.table, output))
            DlssSettings(
                this, outputWidth, outputHeight, quality, q.renderWidth.toInt(), q.renderHeight.toInt(),
                q.minWidth.toInt(), q.minHeight.toInt(), q.maxWidth.toInt(), q.maxHeight.toInt(), q.sharpness,
            )
        }
    }

    public fun stats(): DlssStats {
        checkOpen()
        return Arena.ofConfined().use { scope ->
            val output = scope.allocate(CdlStats.layout)
            raw.checked("${state.backend} NGX_${helper}_GET_STATS_2", raw.stats(state.handle, state.table, output))
            val q = NPointer<CdlStats>(output.address())
            DlssStats(q.allocatedBytes, q.optimizationLevel, q.devBranch)
        }
    }

    internal fun create(
        command: MemorySegment,
        settings: DlssSettings,
        options: DlssCreateOptions,
        cleanup: Cleanup,
        reconstruction: DlssdCreateOptions? = null,
    ): FeatureState {
        checkOpen()
        require(settings.owner === this) { "DLSS settings came from a different session" }
        require((kind == DlssFeatureKind.RAY_RECONSTRUCTION) == (reconstruction != null)) {
            "Requested feature does not match the $kind session"
        }
        ++features
        cleanup.add { --features }
        val scope = Arena.ofConfined()
        cleanup.add(scope::close)
        val vulkan = this is DlssVulkanSession
        val frame = scope.allocate(CdlFrame.layout)
        val images = scope.allocate(when {
            vulkan && reconstruction != null -> CdlVkDenoise.layout
            reconstruction != null -> CdlD3D12Denoise.layout
            vulkan -> CdlVkImages.layout
            else -> CdlD3D12Images.layout
        })
        val description = scope.allocate(CdlCreate.layout)
        val c = NPointer<CdlCreate>(description.address())
        c.renderWidth = settings.renderWidth.toUInt()
        c.renderHeight = settings.renderHeight.toUInt()
        c.outputWidth = settings.outputWidth.toUInt()
        c.outputHeight = settings.outputHeight.toUInt()
        c.quality = settings.quality.value
        c.flags = options.flags
        c.preset = reconstruction?.preset?.value ?: options.preset.value
        c.packedRoughness = (reconstruction?.packedRoughness == true).asByte()
        c.linearDepth = (reconstruction?.linearDepth == true).asByte()
        c.outputSubrects = options.outputSubrects.asByte()
        c.creationNodeMask = options.creationNodeMask
        c.visibilityNodeMask = options.visibilityNodeMask
        val handle = state.handle
        val backend = state.backend
        val out = scope.allocate(ADDRESS)
        raw.checked("${backend}_AllocateParameters", raw.allocateParameters(handle, out))
        val parameters = DlssParametersHandle(out.takePointer("AllocateParameters"))
        cleanup.add { raw.checked("${backend}_DestroyParameters(feature)", raw.destroyParameters(handle, parameters)) }
        val createResult = if (vulkan) {
            raw.checked("NGX_VULKAN_CREATE_${helper}_EXT1", raw.createVulkan(handle, command, parameters, description, out))
        } else {
            raw.checked("NGX_D3D12_CREATE_${helper}_EXT", raw.createD3D12(handle, command, parameters, description, out))
        }
        val feature = DlssFeatureHandle(out.takePointer("CreateFeature"))
        cleanup.add { raw.checked("${backend}_ReleaseFeature", raw.releaseFeature(handle, feature)) }
        return FeatureState(this, settings, options, feature, createResult, frame, images, cleanup)
    }

    final override fun close() {
        if (closed) return
        checkOpen()
        check(features == 0) { "Cannot close DLSS session with $features live features" }
        closed = true
        state.cleanup.release()
    }
}

public class DlssVulkanSession internal constructor(
    state: SessionState,
    public val device: VkDevice,
    private val getInstanceProcAddr: MemorySegment,
    private val getDeviceProcAddr: MemorySegment,
) : DlssSession(state) {
    /** Record into a live command buffer. Submit it and wait for completion before Evaluate. */
    public fun createFeature(
        command: VkCommandBuffer,
        settings: DlssSettings,
        options: DlssCreateOptions = DlssCreateOptions(),
    ): DlssVulkanFeature {
        require(command.device === device) { "Vulkan command buffer has a different device" }
        check(getInstanceProcAddr.isFunctionAddress() && getDeviceProcAddr.isFunctionAddress()) { "Vulkan loader is closed" }
        return acquire { DlssVulkanFeature(create(command.address(), settings, options, it), device) }
    }

    public fun createRayReconstructionFeature(
        command: VkCommandBuffer,
        settings: DlssSettings,
        options: DlssdCreateOptions = DlssdCreateOptions(),
    ): DlssdVulkanFeature {
        require(command.device === device) { "Vulkan command buffer has a different device" }
        check(getInstanceProcAddr.isFunctionAddress() && getDeviceProcAddr.isFunctionAddress()) { "Vulkan loader is closed" }
        return acquire { DlssdVulkanFeature(create(command.address(), settings, options.common, it, options), device, options) }
    }
}

public class DlssD3D12Session internal constructor(state: SessionState) : DlssSession(state) {
    /** Record into a live command list. Submit it and wait for completion before Evaluate. */
    public fun createFeature(
        command: ComRef<*>,
        settings: DlssSettings,
        options: DlssCreateOptions = DlssCreateOptions(),
    ): DlssD3D12Feature = command.withCom("ID3D12GraphicsCommandList") { pointer ->
        acquire { DlssD3D12Feature(create(pointer, settings, options, it)) }
    }

    public fun createRayReconstructionFeature(
        command: ComRef<*>,
        settings: DlssSettings,
        options: DlssdCreateOptions = DlssdCreateOptions(),
    ): DlssdD3D12Feature = command.withCom("ID3D12GraphicsCommandList") { pointer ->
        acquire { DlssdD3D12Feature(create(pointer, settings, options.common, it, options), options) }
    }
}

internal fun Boolean.asByte(): UByte = if (this) 1u else 0u
