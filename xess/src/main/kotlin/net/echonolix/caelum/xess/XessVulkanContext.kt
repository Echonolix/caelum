package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

internal fun VkHandle<*>.pointer(): MemorySegment {
    val address = nativeValue
    require(address != 0L) { "Null Vulkan handle" }
    return MemorySegment.ofAddress(address)
}

/** Borrowed image, view and the subresource range described by that view. */
public class XessVulkanImage(
    public val image: VkImage,
    public val view: VkImageView,
    public val format: VkFormat,
    public val width: Int,
    public val height: Int,
    public val aspectMask: Int = 1,
    public val baseMipLevel: Int = 0,
    public val levelCount: Int = 1,
    public val baseArrayLayer: Int = 0,
    public val layerCount: Int = 1,
) {
    init {
        require(image.device === view.device) { "Vulkan image and view belong to different devices" }
        require(image.nativeValue != 0L && view.nativeValue != 0L) { "Vulkan texture handles must be non-null" }
        require(width > 0 && height > 0 && format != VkFormat.UNDEFINED) { "Invalid XeSS image extent or format" }
        // Vulkan reserves UINT32_MAX for VK_REMAINING_MIP_LEVELS and VK_REMAINING_ARRAY_LAYERS.
        require(aspectMask != 0 && baseMipLevel >= 0 && baseArrayLayer >= 0 &&
            (levelCount > 0 || levelCount == -1) && (layerCount > 0 || layerCount == -1)) {
            "Invalid image subresource range"
        }
    }

    internal fun write(
        target: NPointer<XessVkImageViewInfo>, device: VkDevice,
        origin: XessCoordinate, requiredWidth: Int, requiredHeight: Int,
    ) {
        require(image.device === device) { "XeSS image belongs to another VkDevice" }
        require(origin.x.toLong() + requiredWidth <= width && origin.y.toLong() + requiredHeight <= height) {
            "XeSS image ${width}x$height does not cover the requested region"
        }
        target.imageView = NPointer(view.nativeValue)
        target.image = NPointer(image.nativeValue)
        val range = target.subresourceRange
        range.aspectMask = aspectMask.toUInt()
        range.baseMipLevel = baseMipLevel.toUInt()
        range.levelCount = levelCount.toUInt()
        range.baseArrayLayer = baseArrayLayer.toUInt()
        range.layerCount = layerCount.toUInt()
        target.format = format.value
        target.width = width.toUInt()
        target.height = height.toUInt()
    }
}

/** Borrows [device]. All submitted work must finish before resources or this context are released. */
public class XessVulkanContext internal constructor(
    runtime: XessRuntime, handle: MemorySegment, storage: Arena, public val device: VkDevice,
) : XessContext(runtime, handle, storage, XessBackend.VULKAN) {
    private val frame = storage.allocate(XessVkExecuteParams.layout)

    private fun cacheAddress(cache: VkPipelineCache?): MemorySegment {
        if (cache == null) return MemorySegment.NULL
        require(cache.device === device) { "Pipeline cache belongs to another VkDevice" }
        return cache.pointer()
    }

    private fun heapAddress(heap: VkDeviceMemory?, offset: ULong): Long {
        if (heap == null) {
            require(offset == 0uL) { "Heap offset requires external Vulkan memory" }
            return 0L
        }
        require(heap.device === device) { "Temporary memory belongs to another VkDevice" }
        return heap.pointer().address()
    }

    /** Retain the cache through initialization. The same cache and flags must be supplied to initialize. */
    public fun buildPipelines(flags: Int = 0, blocking: Boolean = false, pipelineCache: VkPipelineCache? = null) {
        val cache = cacheAddress(pipelineCache)
        startBuild(flags, cache.address()) {
            raw.xessVKBuildPipelines(handle, cache, blocking, flags).checkXess(XessFunction.xessVKBuildPipelines)
        }
    }

    /** Initialization is blocking. The caller owns and retains any external memory and pipeline cache. */
    public fun initialize(
        width: Int, height: Int, quality: XessQuality, flags: Int = 0,
        creationNodeMask: UInt = 0u, visibleNodeMask: UInt = 0u,
        tempBufferHeap: VkDeviceMemory? = null, bufferHeapOffset: ULong = 0uL,
        tempTextureHeap: VkDeviceMemory? = null, textureHeapOffset: ULong = 0uL,
        pipelineCache: VkPipelineCache? = null,
    ) {
        requireContext()
        require(flags and XessInitFlag.EXTERNAL_DESCRIPTOR_HEAP.value == 0) {
            "External descriptor heaps are specific to D3D12"
        }
        val cache = cacheAddress(pipelineCache)
        Arena.ofConfined().use { scope ->
            val params = scope.allocate(XessVkInitParams.layout)
            val p = NPointer<XessVkInitParams>(params.address())
            p.outputResolution.setSize(width, height)
            p.qualitySetting = quality
            p.initFlags = flags.toUInt()
            p.creationNodeMask = creationNodeMask
            p.visibleNodeMask = visibleNodeMask
            p.tempBufferHeap = NPointer(heapAddress(tempBufferHeap, bufferHeapOffset))
            p.bufferHeapOffset = bufferHeapOffset
            p.tempTextureHeap = NPointer(heapAddress(tempTextureHeap, textureHeapOffset))
            p.textureHeapOffset = textureHeapOffset
            p.pipelineCache = NPointer(cache.address())
            initializeWith(width, height, flags, cache.address()) {
                raw.xessVKInit(handle, params).checkXess(XessFunction.xessVKInit)
            }
        }
    }

    public fun initParams(): XessSettings = Arena.ofConfined().use { scope ->
        requireInitialized()
        val params = scope.allocate(XessVkInitParams.layout)
        raw.xessVKGetInitParams(handle, params).checkXess(XessFunction.xessVKGetInitParams)
        val p = NPointer<XessVkInitParams>(params.address())
        XessSettings(
            p.outputResolution.x.toInt(), p.outputResolution.y.toInt(), p.qualitySetting, p.initFlags.toInt(),
            p.creationNodeMask, p.visibleNodeMask, p.tempBufferHeap._address, p.bufferHeapOffset,
            p.tempTextureHeap._address, p.textureHeapOffset, p.pipelineCache._address,
        )
    }

    /**
     * Records XeSS work on the supplied command buffer. Inputs must be SHADER_READ_ONLY_OPTIMAL,
     * output GENERAL. Keep all referenced images and views alive until GPU completion.
     */
    public fun execute(
        commandBuffer: VkCommandBuffer,
        color: XessVulkanImage, velocity: XessVulkanImage, depth: XessVulkanImage?, output: XessVulkanImage,
        inputWidth: Int, inputHeight: Int, jitterX: Float, jitterY: Float, resetHistory: Boolean,
        exposureScale: Float = 1f, exposureTexture: XessVulkanImage? = null, responsiveMask: XessVulkanImage? = null,
        origins: XessOrigins = XessOrigins.ZERO,
    ): Int {
        validateFrame(inputWidth, inputHeight, jitterX, jitterY, depth != null, exposureTexture != null, responsiveMask != null)
        require(commandBuffer.device === device) { "XeSS command buffer belongs to another VkDevice" }
        frame.fill(0)
        val p = NPointer<XessVkExecuteParams>(frame.address())
        color.write(p.colorTexture, device, origins.color, inputWidth, inputHeight)
        val highRes = enabled(XessInitFlag.HIGH_RES_MV)
        velocity.write(
            p.velocityTexture, device, origins.velocity,
            if (highRes) outputWidth else inputWidth, if (highRes) outputHeight else inputHeight,
        )
        depth?.write(p.depthTexture, device, origins.depth, inputWidth, inputHeight)
        exposureTexture?.write(p.exposureScaleTexture, device, XessOrigins.ZERO.color, 1, 1)
        responsiveMask?.write(p.responsivePixelMaskTexture, device, origins.responsiveMask, inputWidth, inputHeight)
        output.write(p.outputTexture, device, origins.output, outputWidth, outputHeight)
        p.jitterOffsetX = jitterX
        p.jitterOffsetY = jitterY
        p.exposureScale = exposureScale
        p.resetHistory = if (resetHistory) 1u else 0u
        p.inputWidth = inputWidth.toUInt()
        p.inputHeight = inputHeight.toUInt()
        p.inputColorBase.setOrigin(origins.color)
        p.inputMotionVectorBase.setOrigin(origins.velocity)
        p.inputDepthBase.setOrigin(origins.depth)
        p.inputResponsiveMaskBase.setOrigin(origins.responsiveMask)
        p.outputColorBase.setOrigin(origins.output)
        return raw.xessVKExecute(handle, commandBuffer.pointer(), frame).checkXess(XessFunction.xessVKExecute)
    }
}
