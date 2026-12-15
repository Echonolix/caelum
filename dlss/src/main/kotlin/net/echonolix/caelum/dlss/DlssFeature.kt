package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NType
import net.echonolix.caelum.dlss.handles.DlssFeatureHandle
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.ComPtr
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkDevice
import net.echonolix.caelum.vulkan.handles.nativeValue
import java.lang.foreign.MemorySegment

internal class FeatureState(
    val session: DlssSession,
    val settings: DlssSettings,
    val options: DlssCreateOptions,
    val handle: DlssFeatureHandle,
    val createResult: UInt,
    val frame: MemorySegment,
    val images: MemorySegment,
    val cleanup: Cleanup,
) {
    val raw = session.state.runtime.raw
    val parent = session.state.handle
}

/** Wait for all work using the feature before calling [close]. The session and all GPU objects stay borrowed. */
public abstract class DlssFeature internal constructor(internal val state: FeatureState) : AutoCloseable {
    public val settings: DlssSettings get() = state.settings
    public val createOptions: DlssCreateOptions get() = state.options
    public val createResult: UInt get() = state.createResult
    private var closed = false

    internal fun prepare(jitterX: Float, jitterY: Float, reset: Boolean, width: Int, height: Int, o: DlssFrameOptions) {
        state.session.checkOpen()
        check(!closed) { "DLSS feature is closed" }
        require(jitterX.isFinite() && jitterY.isFinite())
        require(width in settings.minWidth..settings.maxWidth && height in settings.minHeight..settings.maxHeight) {
            "Render subrect $width x $height lies outside NGX's dynamic range"
        }
        require(createOptions.outputSubrects || (o.outputX == 0 && o.outputY == 0)) { "Output subrects are disabled" }
        val f = NPointer<CdlFrame>(state.frame.address())
        f.renderWidth = width.toUInt()
        f.renderHeight = height.toUInt()
        f.jitterX = jitterX
        f.jitterY = jitterY
        f.reset = reset.asByte()
        f.mvScaleX = o.mvScaleX
        f.mvScaleY = o.mvScaleY
        f.preExposure = o.preExposure
        f.exposureScale = o.exposureScale
        f.frameTimeMs = o.frameTimeMs
        f.colorX = o.colorX.toUInt()
        f.colorY = o.colorY.toUInt()
        f.depthX = o.depthX.toUInt()
        f.depthY = o.depthY.toUInt()
        f.motionX = o.motionX.toUInt()
        f.motionY = o.motionY.toUInt()
        f.biasX = o.biasX.toUInt()
        f.biasY = o.biasY.toUInt()
        f.outputX = o.outputX.toUInt()
        f.outputY = o.outputY.toUInt()
        f.invertIndicatorX = o.invertIndicatorX.asByte()
        f.invertIndicatorY = o.invertIndicatorY.asByte()
    }

    final override fun close() {
        if (closed) return
        state.session.checkOpen()
        closed = true
        state.cleanup.release()
    }
}

public class DlssVulkanFeature internal constructor(
    state: FeatureState,
    private val device: VkDevice,
) : DlssFeature(state) {
    private val inputs = VulkanInputs(state, device)

    /** Record DLSS SR. Jitter is in render pixels. Transition images and submit outside this call. */
    public fun evaluate(
        command: VkCommandBuffer,
        color: DlssVulkanImage,
        depth: DlssVulkanImage,
        motion: DlssVulkanImage,
        output: DlssVulkanImage,
        jitterX: Float,
        jitterY: Float,
        reset: Boolean,
        exposure: DlssVulkanImage? = null,
        biasCurrentColorMask: DlssVulkanImage? = null,
        renderWidth: Int = settings.renderWidth,
        renderHeight: Int = settings.renderHeight,
        options: DlssFrameOptions = DlssFrameOptions.DEFAULT,
    ): UInt {
        prepare(jitterX, jitterY, reset, renderWidth, renderHeight, options)
        inputs.write(command, color, depth, motion, output, exposure, biasCurrentColorMask, renderWidth, renderHeight, options)
        return state.raw.checked("NGX_VULKAN_EVALUATE_DLSS_EXT",
            state.raw.evaluateVulkan(state.parent, command.address(), state.handle, state.frame, state.images))
    }
}

public class DlssD3D12Feature internal constructor(state: FeatureState) : DlssFeature(state) {
    private val inputs = D3D12Inputs(state)

    /** Record DLSS SR. All resources must remain alive until the GPU finishes this command list. */
    public fun evaluate(
        command: ComRef<*>,
        color: ComRef<*>,
        depth: ComRef<*>,
        motion: ComRef<*>,
        output: ComRef<*>,
        jitterX: Float,
        jitterY: Float,
        reset: Boolean,
        exposure: ComRef<*>? = null,
        biasCurrentColorMask: ComRef<*>? = null,
        renderWidth: Int = settings.renderWidth,
        renderHeight: Int = settings.renderHeight,
        options: DlssFrameOptions = DlssFrameOptions.DEFAULT,
    ): UInt {
        prepare(jitterX, jitterY, reset, renderWidth, renderHeight, options)
        return inputs.evaluate(command, color, depth, motion, output, exposure, biasCurrentColorMask)
    }
}

internal class VulkanInputs(private val state: FeatureState, private val device: VkDevice) {
    fun write(
        command: VkCommandBuffer, color: DlssVulkanImage, depth: DlssVulkanImage, motion: DlssVulkanImage, output: DlssVulkanImage,
        exposure: DlssVulkanImage?, biasCurrentColorMask: DlssVulkanImage?, renderWidth: Int, renderHeight: Int, options: DlssFrameOptions,
    ) {
        val settings = state.settings
        require(command.device === device) { "Vulkan command buffer has a different device" }
        require(color.image.nativeValue != output.image.nativeValue) { "DLSS color and output must be distinct" }
        state.images.fill(0)
        val r = if (state.session.kind == DlssFeatureKind.RAY_RECONSTRUCTION) {
            NPointer<CdlVkDenoise>(state.images.address()).images
        } else NPointer<CdlVkImages>(state.images.address())
        val lowRes = state.options.flags and DlssFlags.MV_LOW_RES != 0u
        r.color.write(color, options.colorX, options.colorY, renderWidth, renderHeight)
        r.depth.write(depth, options.depthX, options.depthY, renderWidth, renderHeight)
        r.motion.write(motion, options.motionX, options.motionY,
            if (lowRes) renderWidth else settings.outputWidth, if (lowRes) renderHeight else settings.outputHeight)
        r.output.write(output, options.outputX, options.outputY, settings.outputWidth, settings.outputHeight)
        if (exposure != null) r.exposure.write(exposure, 0, 0, 1, 1)
        if (biasCurrentColorMask != null) r.bias.write(biasCurrentColorMask, options.biasX, options.biasY, renderWidth, renderHeight)
    }

    fun NPointer<CdlVkImage>.write(i: DlssVulkanImage, x: Int, y: Int, w: Int, h: Int) {
        require(i.image.device === device) { "Vulkan image has a different device" }
        require(x <= i.width - w && y <= i.height - h) { "DLSS subrect exceeds the Vulkan image" }
        image = NPointer<NType>(i.image.nativeValue)
        view = NPointer<NType>(i.view.nativeValue)
        format = i.format.value
        width = i.width.toUInt()
        height = i.height.toUInt()
        aspectMask = i.aspectMask.toUInt()
        baseMipLevel = i.baseMipLevel.toUInt()
        levelCount = i.levelCount.toUInt()
        baseArrayLayer = i.baseArrayLayer.toUInt()
        layerCount = i.layerCount.toUInt()
    }
}

internal class D3D12Inputs(private val state: FeatureState) {
    private val rr = state.session.kind == DlssFeatureKind.RAY_RECONSTRUCTION
    private val guides = NPointer<CdlD3D12Denoise>(state.images.address())
    private val resources = arrayOfNulls<ComRef<*>>(if (rr) 13 else 7)
    private val images = if (rr) guides.images else NPointer<CdlD3D12Images>(state.images.address())
    private var list = MemorySegment.NULL
    private var result = 0u

    // Cache the callbacks once. Nested withAddress scopes keep all owned COM
    // references alive for the entire native call, including optional inputs.
    private val callbacks: Array<(MemorySegment) -> Unit> = Array(resources.size) { index ->
        { segment ->
            val pointer = NPointer<NType>(segment.address())
            when (index) {
                0 -> list = segment
                1 -> images.color = pointer
                2 -> images.depth = pointer
                3 -> images.motion = pointer
                4 -> images.output = pointer
                5 -> images.exposure = pointer
                6 -> images.bias = pointer
                7 -> guides.diffuseAlbedo = pointer
                8 -> guides.specularAlbedo = pointer
                9 -> guides.normals = pointer
                10 -> guides.roughness = pointer
                11 -> guides.diffuseHitDistance = pointer
                12 -> guides.specularHitDistance = pointer
            }
            borrow(index + 1)
        }
    }

    private fun borrow(index: Int) {
        if (index == resources.size) {
            require(images.color._address != images.output._address) { "DLSS color and output must be distinct" }
            result = if (rr) {
                state.raw.checked("NGX_D3D12_EVALUATE_DLSSD_EXT",
                    state.raw.evaluateDlssdD3D12(state.parent, list, state.handle, state.frame, state.images))
            } else {
                state.raw.checked("NGX_D3D12_EVALUATE_DLSS_EXT",
                    state.raw.evaluateD3D12(state.parent, list, state.handle, state.frame, state.images))
            }
            return
        }
        val ref = resources[index]
        ref?.checkType(if (index == 0) "ID3D12GraphicsCommandList" else "ID3D12Resource")
        if (ref is ComPtr<*>) ref.withAddress(callbacks[index]) else callbacks[index](ref?.segment ?: MemorySegment.NULL)
    }

    fun evaluate(
        command: ComRef<*>, color: ComRef<*>, depth: ComRef<*>, motion: ComRef<*>, output: ComRef<*>,
        exposure: ComRef<*>?, biasCurrentColorMask: ComRef<*>?, diffuseAlbedo: ComRef<*>? = null,
        specularAlbedo: ComRef<*>? = null, normals: ComRef<*>? = null, roughness: ComRef<*>? = null,
        diffuseHitDistance: ComRef<*>? = null, specularHitDistance: ComRef<*>? = null,
    ): UInt {
        resources[0] = command
        resources[1] = color
        resources[2] = depth
        resources[3] = motion
        resources[4] = output
        resources[5] = exposure
        resources[6] = biasCurrentColorMask
        if (rr) {
            resources[7] = diffuseAlbedo
            resources[8] = specularAlbedo
            resources[9] = normals
            resources[10] = roughness
            resources[11] = diffuseHitDistance
            resources[12] = specularHitDistance
        }
        try {
            borrow(0)
            return result
        } finally {
            resources.fill(null)
            list = MemorySegment.NULL
        }
    }
}
