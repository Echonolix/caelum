package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkDevice
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT

private fun MemorySegment.matrix(address: Long, values: FloatArray) {
    require(values.size == 16 && values.all { it.isFinite() }) { "DLSSD requires a finite 4×4 camera matrix" }
    MemorySegment.copy(values, 0, this, JAVA_FLOAT, address - address(), 16)
}

/** One NGX Ray Reconstruction feature. The output is already at display resolution. */
public class DlssdVulkanFeature internal constructor(
    state: FeatureState,
    device: VkDevice,
    public val reconstructionOptions: DlssdCreateOptions,
) : DlssFeature(state) {
    private val inputs = VulkanInputs(state, device)
    private val guides = NPointer<CdlVkDenoise>(state.images.address())

    /** All guides refer to the same rendered frame. For packed normals pass null for roughness. */
    public fun evaluate(
        command: VkCommandBuffer,
        color: DlssVulkanImage,
        depth: DlssVulkanImage,
        motion: DlssVulkanImage,
        output: DlssVulkanImage,
        diffuseAlbedo: DlssVulkanImage,
        specularAlbedo: DlssVulkanImage,
        normals: DlssVulkanImage,
        roughness: DlssVulkanImage?,
        worldToView: FloatArray,
        viewToClip: FloatArray,
        jitterX: Float,
        jitterY: Float,
        reset: Boolean,
        diffuseHitDistance: DlssVulkanImage? = null,
        specularHitDistance: DlssVulkanImage? = null,
        exposure: DlssVulkanImage? = null,
        biasCurrentColorMask: DlssVulkanImage? = null,
        renderWidth: Int = settings.renderWidth,
        renderHeight: Int = settings.renderHeight,
        options: DlssFrameOptions = DlssFrameOptions.DEFAULT,
    ): UInt {
        prepare(jitterX, jitterY, reset, renderWidth, renderHeight, options)
        require(reconstructionOptions.packedRoughness == (roughness == null)) { "Roughness packing does not match DLSSD creation" }
        inputs.write(command, color, depth, motion, output, exposure, biasCurrentColorMask, renderWidth, renderHeight, options)
        with(inputs) {
            guides.diffuseAlbedo.write(diffuseAlbedo, 0, 0, renderWidth, renderHeight)
            guides.specularAlbedo.write(specularAlbedo, 0, 0, renderWidth, renderHeight)
            guides.normals.write(normals, 0, 0, renderWidth, renderHeight)
            if (roughness != null) guides.roughness.write(roughness, 0, 0, renderWidth, renderHeight)
            if (diffuseHitDistance != null) guides.diffuseHitDistance.write(diffuseHitDistance, 0, 0, renderWidth, renderHeight)
            if (specularHitDistance != null) guides.specularHitDistance.write(specularHitDistance, 0, 0, renderWidth, renderHeight)
        }
        state.images.matrix(guides.worldToView._address, worldToView)
        state.images.matrix(guides.viewToClip._address, viewToClip)
        return state.raw.checked("NGX_VULKAN_EVALUATE_DLSSD_EXT",
            state.raw.evaluateDlssdVulkan(state.parent, command.address(), state.handle, state.frame, state.images))
    }
}

/** One NGX Ray Reconstruction feature. Do not run a second super-resolution pass on its output. */
public class DlssdD3D12Feature internal constructor(
    state: FeatureState,
    public val reconstructionOptions: DlssdCreateOptions,
) : DlssFeature(state) {
    private val inputs = D3D12Inputs(state)
    private val guides = NPointer<CdlD3D12Denoise>(state.images.address())

    /** All inputs stay borrowed through the final fence. Matrices contain sixteen elements in SDK order. */
    public fun evaluate(
        command: ComRef<*>,
        color: ComRef<*>,
        depth: ComRef<*>,
        motion: ComRef<*>,
        output: ComRef<*>,
        diffuseAlbedo: ComRef<*>,
        specularAlbedo: ComRef<*>,
        normals: ComRef<*>,
        roughness: ComRef<*>?,
        worldToView: FloatArray,
        viewToClip: FloatArray,
        jitterX: Float,
        jitterY: Float,
        reset: Boolean,
        diffuseHitDistance: ComRef<*>? = null,
        specularHitDistance: ComRef<*>? = null,
        exposure: ComRef<*>? = null,
        biasCurrentColorMask: ComRef<*>? = null,
        renderWidth: Int = settings.renderWidth,
        renderHeight: Int = settings.renderHeight,
        options: DlssFrameOptions = DlssFrameOptions.DEFAULT,
    ): UInt {
        prepare(jitterX, jitterY, reset, renderWidth, renderHeight, options)
        require(reconstructionOptions.packedRoughness == (roughness == null)) { "Roughness packing does not match DLSSD creation" }
        state.images.matrix(guides.worldToView._address, worldToView)
        state.images.matrix(guides.viewToClip._address, viewToClip)
        return inputs.evaluate(command, color, depth, motion, output, exposure, biasCurrentColorMask,
            diffuseAlbedo, specularAlbedo, normals, roughness, diffuseHitDistance, specularHitDistance)
    }
}
