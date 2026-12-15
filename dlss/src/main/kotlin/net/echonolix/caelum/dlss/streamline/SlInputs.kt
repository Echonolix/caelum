package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NType
import net.echonolix.caelum.dlss.DlssVulkanImage
import net.echonolix.caelum.dlss.address
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dlss.withCom
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.enums.VkImageLayout
import net.echonolix.caelum.vulkan.flags.VkImageUsageFlags
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkDeviceMemory
import net.echonolix.caelum.vulkan.handles.nativeValue
import java.lang.foreign.MemorySegment

/** Row-major matrices without temporal jitter. Scale pixel motion by the inverse motion buffer dimensions. */
public class SlConstants(
    public val cameraViewToClip: FloatArray,
    public val clipToCameraView: FloatArray,
    public val clipToPrevClip: FloatArray,
    public val prevClipToClip: FloatArray,
    public val jitterX: Float,
    public val jitterY: Float,
    public val mvScaleX: Float,
    public val mvScaleY: Float,
    public val cameraNear: Float,
    public val cameraFar: Float,
    public val cameraFov: Float,
    public val cameraAspectRatio: Float,
    public val reset: Boolean,
    public val cameraPos: FloatArray = floatArrayOf(0f, 0f, 0f),
    public val cameraUp: FloatArray = floatArrayOf(0f, 1f, 0f),
    public val cameraRight: FloatArray = floatArrayOf(1f, 0f, 0f),
    public val cameraFwd: FloatArray = floatArrayOf(0f, 0f, 1f),
    public val depthInverted: Boolean = false,
    public val cameraMotionIncluded: Boolean = true,
    public val motionVectors3D: Boolean = false,
    public val orthographicProjection: Boolean = false,
    public val motionVectorsDilated: Boolean = false,
    public val motionVectorsJittered: Boolean = false,
    public val motionVectorsInvalidValue: Float = Float.MAX_VALUE,
    public val minRelativeLinearDepthObjectSeparation: Float = 40f,
    public val pinholeX: Float = 0f,
    public val pinholeY: Float = 0f,
    public val clipToLensClip: FloatArray? = null,
) {
    init {
        require(cameraViewToClip.size == 16 && clipToCameraView.size == 16 && clipToPrevClip.size == 16 && prevClipToClip.size == 16)
        require(clipToLensClip == null || clipToLensClip.size == 16)
        require(cameraPos.size == 3 && cameraUp.size == 3 && cameraRight.size == 3 && cameraFwd.size == 3)
        require(jitterX.isFinite() && jitterY.isFinite() && pinholeX.isFinite() && pinholeY.isFinite())
        require(mvScaleX.isFinite() && mvScaleY.isFinite() && mvScaleX != 0f && mvScaleY != 0f)
        require(cameraNear >= 0f && cameraFar > cameraNear && cameraFar.isFinite())
        require(cameraFov > 0f && cameraFov < Math.PI && cameraAspectRatio > 0f && cameraAspectRatio.isFinite())
        require(minRelativeLinearDepthObjectSeparation.isFinite() && minRelativeLinearDepthObjectSeparation >= 0f)
        require(cameraMotionIncluded || motionVectorsInvalidValue != Float.MAX_VALUE)
    }

    internal fun write(data: MemorySegment) {
        val c = NPointer<CslConstants>(data.address())
        data.writeFloats(c.cameraViewToClip._address, cameraViewToClip)
        data.writeFloats(c.clipToCameraView._address, clipToCameraView)
        data.writeFloats(c.clipToPrevClip._address, clipToPrevClip)
        data.writeFloats(c.prevClipToClip._address, prevClipToClip)
        data.writeFloats(c.clipToLensClip._address, clipToLensClip ?: IDENTITY)
        data.writeFloats(c.cameraPos._address, cameraPos)
        data.writeFloats(c.cameraUp._address, cameraUp)
        data.writeFloats(c.cameraRight._address, cameraRight)
        data.writeFloats(c.cameraFwd._address, cameraFwd)
        c.jitterX = jitterX
        c.jitterY = jitterY
        c.mvScaleX = mvScaleX
        c.mvScaleY = mvScaleY
        c.pinholeX = pinholeX
        c.pinholeY = pinholeY
        c.cameraNear = cameraNear
        c.cameraFar = cameraFar
        c.cameraFov = cameraFov
        c.cameraAspectRatio = cameraAspectRatio
        c.reset = reset.flag()
        c.depthInverted = depthInverted.flag()
        c.cameraMotionIncluded = cameraMotionIncluded.flag()
        c.motionVectors3D = motionVectors3D.flag()
        c.orthographicProjection = orthographicProjection.flag()
        c.motionVectorsDilated = motionVectorsDilated.flag()
        c.motionVectorsJittered = motionVectorsJittered.flag()
        c.motionVectorsInvalidValue = motionVectorsInvalidValue
        c.minRelativeLinearDepthObjectSeparation = minRelativeLinearDepthObjectSeparation
    }
}

private val IDENTITY = FloatArray(16) { if (it % 5 == 0) 1f else 0f }

public enum class SlBuffer(public val value: Int) {
    DEPTH(0), MOTION_VECTORS(1), HUD_LESS_COLOR(2), SCALING_INPUT_COLOR(3), SCALING_OUTPUT_COLOR(4),
    EXPOSURE(13), UI_COLOR_AND_ALPHA(23), BIAS_CURRENT_COLOR(29),
}
public enum class SlLifecycle(public val value: Int) { NOW(0), UNTIL_PRESENT(1), UNTIL_EVALUATE(2) }

public data class SlExtent(public val left: Int, public val top: Int, public val width: Int, public val height: Int) {
    init {
        require(left >= 0 && top >= 0 && width > 0 && height > 0)
    }
}

/** The state must match the point of use indicated by lifecycle. Keep the resource alive through the last GPU use. */
public class SlD3D12Tag(
    public val type: SlBuffer,
    public val resource: ComRef<*>,
    public val state: Int,
    public val width: Int,
    public val height: Int,
    public val lifecycle: SlLifecycle = SlLifecycle.UNTIL_PRESENT,
    public val extent: SlExtent? = null,
) {
    init {
        require(width > 0 && height > 0 && state != -1)
        extent?.let { require(it.left <= width - it.width && it.top <= height - it.height) }
    }
}

/** All handles remain owned by the application, including memory, view and image. */
public class SlVulkanTag(
    public val type: SlBuffer,
    public val image: DlssVulkanImage,
    public val memory: VkDeviceMemory,
    public val layout: VkImageLayout,
    public val usage: VkImageUsageFlags,
    public val lifecycle: SlLifecycle = SlLifecycle.UNTIL_PRESENT,
    public val extent: SlExtent? = null,
    public val flags: Int = 0,
) {
    init {
        require(memory.device === image.image.device && memory.nativeValue != 0L)
        require(image.baseMipLevel == 0 && image.baseArrayLayer == 0)
        require(layout != VkImageLayout.UNDEFINED && usage.value != 0)
        extent?.let { require(it.left <= image.width - it.width && it.top <= image.height - it.height) }
    }
}

/** Submit once per token and viewport, shared by super resolution and frame generation. */
public fun SlFrame.constants(values: SlConstants, viewport: Int = 0): Int {
    checkCurrent()
    require(viewport >= 0)
    values.write(owner.constantsData)
    return owner.raw.result("slSetConstants", owner.raw.constants(owner.session, token, viewport, owner.constantsData))
}

private fun StreamlineRuntime.tagAt(index: Int): NPointer<CslTag> =
    NPointer(tagData.address() + index * CslTag.layout.byteSize())

private fun NPointer<CslTag>.describe(
    buffer: SlBuffer, life: SlLifecycle, native: Long, currentState: Int, w: Int, h: Int, area: SlExtent?,
) {
    type = buffer.value.toUInt()
    lifecycle = life.value.toUInt()
    resource = NPointer<NType>(native)
    state = currentState.toUInt()
    width = w.toUInt()
    height = h.toUInt()
    top = (area?.top ?: 0).toUInt()
    left = (area?.left ?: 0).toUInt()
    extentWidth = (area?.width ?: w).toUInt()
    extentHeight = (area?.height ?: h).toUInt()
}

private fun SlFrame.beginTags(count: Int, viewport: Int) {
    checkCurrent()
    require(count in 1..SlBuffer.entries.size && viewport >= 0)
    owner.tagData.asSlice(0, CslTag.layout.byteSize() * count).fill(0)
}

private fun SlFrame.sendTags(command: MemorySegment, count: Int, viewport: Int): Int =
    owner.raw.result("slSetTagForFrame", owner.raw.tag(owner.session, token, viewport, command, owner.tagData, count))

public fun SlFrame.tag(command: ComRef<*>, tags: List<SlD3D12Tag>, viewport: Int = 0): Int {
    owner.checkBound(SlBackend.D3D12)
    beginTags(tags.size, viewport)
    return command.withCom("ID3D12GraphicsCommandList") { list ->
        // Hold ComPtr locks through the entire downcall, including all earlier resource slots.
        fun borrow(index: Int, seen: Int): Int {
            if (index == tags.size) return sendTags(list, index, viewport)
            val t = tags[index]
            val mask = 1 shl t.type.ordinal
            require(seen and mask == 0) { "Duplicate Streamline resource ${t.type}" }
            return t.resource.withCom("ID3D12Resource") {
                owner.tagAt(index).describe(t.type, t.lifecycle, it.address(), t.state, t.width, t.height, t.extent)
                borrow(index + 1, seen or mask)
            }
        }
        borrow(0, 0)
    }
}

public fun SlFrame.tag(command: VkCommandBuffer, tags: List<SlVulkanTag>, viewport: Int = 0): Int {
    owner.checkBound(SlBackend.VULKAN)
    beginTags(tags.size, viewport)
    require(command.device === owner.device)
    var seen = 0
    for (index in tags.indices) {
        val t = tags[index]
        val i = t.image
        val mask = 1 shl t.type.ordinal
        require(seen and mask == 0) { "Duplicate Streamline resource ${t.type}" }
        seen = seen or mask
        require(i.image.device === owner.device)
        val out = owner.tagAt(index)
        out.describe(t.type, t.lifecycle, i.image.nativeValue, t.layout.value, i.width, i.height, t.extent)
        out.view = NPointer<NType>(i.view.nativeValue)
        out.memory = NPointer<NType>(t.memory.nativeValue)
        out.nativeFormat = i.format.value.toUInt()
        out.mipLevels = i.levelCount.toUInt()
        out.arrayLayers = i.layerCount.toUInt()
        out.flags = t.flags.toUInt()
        out.usage = t.usage.value.toUInt()
    }
    return sendTags(command.address(), tags.size, viewport)
}

/** Remove any retained tags before a menu, pause or resolution change. */
public fun SlFrame.clearTags(types: List<SlBuffer> = SlBuffer.entries, viewport: Int = 0): Int {
    beginTags(types.size, viewport)
    for (index in types.indices) {
        val tag = owner.tagAt(index)
        tag.type = types[index].value.toUInt()
        tag.lifecycle = SlLifecycle.UNTIL_PRESENT.value.toUInt()
    }
    return sendTags(MemorySegment.NULL, types.size, viewport)
}

public fun SlFrame.evaluateDlss(command: ComRef<*>, viewport: Int = 0): Int {
    checkCurrent()
    owner.checkBound(SlBackend.D3D12)
    check(owner.superResolution)
    require(viewport >= 0)
    return command.withCom("ID3D12GraphicsCommandList") {
        owner.raw.result("slEvaluateFeature(DLSS)", owner.raw.evaluateDlss(owner.session, token, viewport, it))
    }
}

public fun SlFrame.evaluateDlss(command: VkCommandBuffer, viewport: Int = 0): Int {
    checkCurrent()
    owner.checkBound(SlBackend.VULKAN)
    check(owner.superResolution)
    require(viewport >= 0 && command.device === owner.device)
    return owner.raw.result("slEvaluateFeature(DLSS)", owner.raw.evaluateDlss(owner.session, token, viewport, command.address()))
}
