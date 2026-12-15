package net.echonolix.caelum.fsr

import net.echonolix.caelum.NFloat
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NValue
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.nullptr
import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.flags.VkImageUsageFlags
import net.echonolix.caelum.vulkan.handles.VkCommandBuffer
import net.echonolix.caelum.vulkan.handles.VkImage
import net.echonolix.caelum.vulkan.structs.VkImageCreateInfo
import net.echonolix.caelum.vulkan.structs.arrayLayers
import net.echonolix.caelum.vulkan.structs.depth
import net.echonolix.caelum.vulkan.structs.extent
import net.echonolix.caelum.vulkan.structs.flags
import net.echonolix.caelum.vulkan.structs.format
import net.echonolix.caelum.vulkan.structs.height
import net.echonolix.caelum.vulkan.structs.imageType
import net.echonolix.caelum.vulkan.structs.mipLevels
import net.echonolix.caelum.vulkan.structs.usage
import net.echonolix.caelum.vulkan.structs.width
import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.lang.invoke.MethodHandles
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

public data class FsrVec3(public val x: Float, public val y: Float, public val z: Float) {
    init {
        require(x.isFinite() && y.isFinite() && z.isFinite())
    }

    internal fun normalized(): Boolean = abs(x * x + y * y + z * z - 1f) < 0.001f

    internal fun write(out: NPointer<NFloat>) {
        val vector = out.segment.reinterpret(3L * JAVA_FLOAT.byteSize())
        vector.set(JAVA_FLOAT, 0, x)
        vector.set(JAVA_FLOAT, 4, y)
        vector.set(JAVA_FLOAT, 8, z)
    }
}

/** World-space position and unit directions. The default looks along +Z from the origin. */
public data class FsrCamera(
    public val position: FsrVec3 = FsrVec3(0f, 0f, 0f),
    public val up: FsrVec3 = FsrVec3(0f, 1f, 0f),
    public val right: FsrVec3 = FsrVec3(1f, 0f, 0f),
    public val forward: FsrVec3 = FsrVec3(0f, 0f, 1f),
) {
    init {
        require(up.normalized() && right.normalized() && forward.normalized()) { "Expected normalized camera axes" }
    }
}

/** Input resources and every borrowed pointee must survive their last GPU use. */
public class FsrGenerationFrame(
    public val frameId: Long,
    public val renderSize: FsrExtent,
    public val depth: FsrResource,
    public val motionVectors: FsrResource,
    public val jitter: FsrJitter,
    public val motionVectorScale: FsrJitter,
    public val frameTimeDeltaMs: Float,
    public val cameraNear: Float,
    public val cameraFar: Float,
    public val cameraFovAngleVertical: Float,
    public val reset: Boolean = false,
    public val enabled: Boolean = true,
    public val hudlessColor: FsrResource? = null,
    public val ui: FsrResource? = null,
    public val uiFlags: UInt = 2u,
    public val viewSpaceToMetersFactor: Float = 1f,
    public val camera: FsrCamera = DEFAULT_CAMERA,
    public val dispatchFlags: UInt = 0u,
    public val allowAsyncWorkloads: Boolean = false,
    public val distortionField: FsrResource? = null,
    public val onlyPresentGenerated: Boolean = false,
) {
    init {
        require(frameId >= 0)
        require(jitter.x.isFinite() && jitter.y.isFinite())
        require(motionVectorScale.x.isFinite() && motionVectorScale.y.isFinite())
        require(frameTimeDeltaMs.isFinite() && frameTimeDeltaMs >= 0f)
        require(cameraNear.isFinite() && cameraFar.isFinite() && cameraFar != cameraNear)
        require(cameraFovAngleVertical > 0f && cameraFovAngleVertical < Math.PI)
        require(viewSpaceToMetersFactor > 0f && viewSpaceToMetersFactor.isFinite())
        require(uiFlags and 3u == uiFlags) { "Invalid FFX UI composition flags" }
        require(dispatchFlags and 8u == 0u) { "The managed FG path requires swapchain notification" }
    }

    private companion object {
        val DEFAULT_CAMERA = FsrCamera()
    }
}

/**
 * An optional replacement for automatic UI composition. Record all output commands on the supplied
 * list. The descriptor is valid only until the callback returns, possibly on an SDK thread.
 */
public fun interface FsrPresentCallback {
    public fun compose(description: NPointer<FfxCallbackDescFrameGenerationPresent>): UInt
}

/** Native callbacks cannot propagate exceptions to FFX. Report them on the owner thread. */
internal class FsrGenerationCallbacks(
    private val state: FsrEffectState,
    private val present: FsrPresentCallback?,
) {
    private val failure = AtomicReference<Throwable?>()
    val dispatchCount = AtomicLong()
    val generatedFrames = AtomicLong()
    val lastFrameId = AtomicLong(-1L)
    private val linker = Linker.nativeLinker()
    private val type = FsrGenerationDescriptors.DISPATCH_CALLBACK
    private val dispatchMethod = MethodHandles.lookup().findVirtual(javaClass, "dispatch", type.toMethodType())
    val dispatchStub: MemorySegment = linker.upcallStub(dispatchMethod.bindTo(this), type, state.arena)
    val presentStub: MemorySegment = if (present == null) MemorySegment.NULL else {
        val descriptor = FsrGenerationDescriptors.PRESENT_CALLBACK
        val method = MethodHandles.lookup().findVirtual(javaClass, "compose", descriptor.toMethodType())
        linker.upcallStub(method.bindTo(this), descriptor, state.arena)
    }

    @Suppress("unused")
    private fun dispatch(params: MemorySegment, context: MemorySegment): Int = try {
        require(context.address() == state.cell.address() && params.address() != 0L) { "Foreign FG callback" }
        val desc = NPointer<FfxDispatchDescFrameGeneration>(params.address())
        require(desc.header.type == FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION) { "Invalid FG dispatch descriptor" }
        require(desc.numGeneratedFrames <= 4u) { "Too many FG targets" }
        val result = state.runtime.raw.dispatchGeneratedFrame(state.cell, params)
        state.runtime.checkResult("ffxDispatch(FrameGeneration callback)", result.toUInt())
        dispatchCount.incrementAndGet()
        generatedFrames.addAndGet(desc.numGeneratedFrames.toLong())
        lastFrameId.set(desc.frameID.toLong())
        result
    } catch (cause: Throwable) {
        failure.compareAndSet(null, cause)
        if (cause is FsrException) cause.code.toInt() else 3
    }

    @Suppress("unused")
    private fun compose(params: MemorySegment, context: MemorySegment): Int = try {
        require(context.address() == state.cell.address() && params.address() != 0L) { "Foreign present callback" }
        val desc = NPointer<FfxCallbackDescFrameGenerationPresent>(params.address())
        require(desc.header.type == FFX_API_CALLBACK_DESC_TYPE_FRAMEGENERATION_PRESENT) { "Invalid present descriptor" }
        val result = checkNotNull(present).compose(desc)
        state.runtime.checkResult("FfxApiPresentCallbackFunc", result)
        result.toInt()
    } catch (cause: Throwable) {
        failure.compareAndSet(null, cause)
        if (cause is FsrException) cause.code.toInt() else 3
    }

    fun checkFailure() {
        failure.getAndSet(null)?.let { throw IllegalStateException("FSR generation callback failed", it) }
    }
}

public class FsrFrameGenerator internal constructor(
    private val swapchain: FsrSwapchain,
    private val state: FsrEffectState,
    public val providerVersion: FsrVersion,
    public val maxRenderSize: FsrExtent,
    public val displaySize: FsrExtent,
    public val flags: UInt,
    private val hudlessFormat: UInt?,
    presentCallback: FsrPresentCallback?,
) : AutoCloseable {
    private val callbacks = FsrGenerationCallbacks(state, presentCallback)
    private val config = FfxConfigureDescFrameGeneration.allocate(state.scope).ptr()
    private val distortion = FfxConfigureDescFrameGenerationRegisterDistortionFieldResource.allocate(state.scope).ptr()
    private val prepare = FfxDispatchDescFrameGenerationPrepareV2.allocate(state.scope).ptr()
    private val empty = FfxApiResource.allocate(state.scope).ptr()
    private var lastInput = -1L
    private var registeredUi = false
    private var lastCommand: ComRef<*>? = null

    /** Successful dispatch callbacks and requested output count. Use presentation telemetry for delivered frames. */
    public val dispatchCount: Long get() = callbacks.dispatchCount.get()
    public val generatedFrames: Long get() = callbacks.generatedFrames.get()
    public val lastDispatchFrameId: Long get() = callbacks.lastFrameId.get()

    public fun checkCallbacks(): Unit = callbacks.checkFailure()

    public fun image(resource: ComRef<*>, state: UInt = 4u, additionalUsage: UInt = 0u): FsrResource {
        this.state.requireOpen()
        val backend = requireNotNull(this.state.backend as? FsrD3D12Backend) { "Expected a D3D12 FG context" }
        return D3D12.bind(this, backend.device, resource, state, additionalUsage)
    }

    public fun image(
        image: VkImage, format: VkFormat, extent: FsrExtent, usage: VkImageUsageFlags,
        state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource = bind(image, FsrResources.describeImageVK(
        1, format.value, extent.width.toUInt(), extent.height.toUInt(), 1u, 1u, 1u, 0u, usage.value.toUInt(), additionalUsage,
    ), state)

    public fun image(
        image: VkImage, createInfo: NValue<VkImageCreateInfo>, state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource = image(image, createInfo.ptr(), state, additionalUsage)

    public fun image(
        image: VkImage, createInfo: NPointer<VkImageCreateInfo>, state: UInt = 4u, additionalUsage: UInt = 0u,
    ): FsrResource {
        require(createInfo._address != 0L)
        return bind(image, with(createInfo) {
            FsrResources.describeImageVK(imageType.value, format.value, extent.width, extent.height, extent.depth,
                mipLevels, arrayLayers, flags.value.toUInt(), usage.value.toUInt(), additionalUsage)
        }, state)
    }

    private fun bind(image: VkImage, description: FsrResourceDescription, current: UInt): FsrResource {
        state.requireOpen()
        val backend = requireNotNull(state.backend as? FsrVulkanBackend) { "Expected a Vulkan FG context" }
        require(image.device === backend.device && image.value != 0L) { "Expected a live VkImage on this FG device" }
        return FsrResource(this, image.value, null, description, current)
    }

    public fun prepare(commandList: ComRef<*>, frame: FsrGenerationFrame) {
        state.requireOpen()
        val backend = requireNotNull(state.backend as? FsrD3D12Backend)
        commandList.accessAddress {
            if (lastCommand !== commandList) {
                require(D3D12.commandPattern.matches(commandList.type.name)) { "Expected ID3D12GraphicsCommandList" }
                D3D12.checkOwner(backend.device, commandList)
                lastCommand = commandList
            }
            record(it, frame)
        }
    }

    public fun prepare(commandList: VkCommandBuffer, frame: FsrGenerationFrame) {
        state.requireOpen()
        val backend = requireNotNull(state.backend as? FsrVulkanBackend)
        require(commandList.device === backend.device && commandList.value != 0L) { "Expected a command buffer on this FG device" }
        record(MemorySegment.ofAddress(commandList.value), frame)
    }

    private fun record(command: MemorySegment, frame: FsrGenerationFrame) {
        checkCallbacks()
        require(frame.frameId > lastInput) { "Expected an increasing Frame Generation frame ID" }
        require(frame.renderSize.fitsIn(maxRenderSize)) { "Render size exceeds FG capacity" }
        require(!frame.allowAsyncWorkloads || flags and 1u != 0u) { "Async FG was not enabled at creation" }
        require(frame.hudlessColor == null || frame.hudlessColor.description.format == hudlessFormat) {
            "Declare the HUD-less format at FG creation"
        }
        config.swapChain = swapchain.address.pointer()
        config.frameGenerationEnabled = if (frame.enabled) 1u else 0u
        config.frameGenerationCallback = if (frame.enabled) callbacks.dispatchStub.pointer() else MemorySegment.NULL.pointer()
        config.frameGenerationCallbackUserContext = if (frame.enabled) state.cell.pointer() else MemorySegment.NULL.pointer()
        config.presentCallback = callbacks.presentStub.pointer()
        config.presentCallbackUserContext = if (callbacks.presentStub.address() != 0L) state.cell.pointer() else MemorySegment.NULL.pointer()
        config.allowAsyncWorkloads = if (frame.allowAsyncWorkloads) 1u else 0u
        config.flags = frame.dispatchFlags
        config.onlyPresentGenerated = if (frame.onlyPresentGenerated) 1u else 0u
        config.generationRect.width = displaySize.width
        config.generationRect.height = displaySize.height
        config.frameID = frame.frameId.toULong()
        if (frame.hudlessColor == null) config.HUDLessColor = empty
        else frame.hudlessColor.write(this, config.HUDLessColor, displaySize)
        if (frame.distortionField == null) {
            config.header.pNext = nullptr()
        } else {
            frame.distortionField.write(this, distortion.distortionField, displaySize)
            config.header.pNext = distortion.header
        }

        if (frame.enabled) {
            prepare.commandList = command.pointer()
            prepare.frameID = config.frameID
            prepare.flags = frame.dispatchFlags
            prepare.renderSize.write(frame.renderSize)
            prepare.jitterOffset.x = frame.jitter.x
            prepare.jitterOffset.y = frame.jitter.y
            prepare.motionVectorScale.x = frame.motionVectorScale.x
            prepare.motionVectorScale.y = frame.motionVectorScale.y
            prepare.frameTimeDelta = frame.frameTimeDeltaMs
            prepare.reset = if (frame.reset) 1u else 0u
            prepare.cameraNear = frame.cameraNear
            prepare.cameraFar = frame.cameraFar
            prepare.cameraFovAngleVertical = frame.cameraFovAngleVertical
            prepare.viewSpaceToMetersFactor = frame.viewSpaceToMetersFactor
            frame.depth.write(this, prepare.depth, frame.renderSize)
            val motionExtent = if (flags and 2u == 0u) frame.renderSize else displaySize
            frame.motionVectors.write(this, prepare.motionVectors, motionExtent)
            frame.camera.position.write(prepare.cameraPosition)
            frame.camera.up.write(prepare.cameraUp)
            frame.camera.right.write(prepare.cameraRight)
            frame.camera.forward.write(prepare.cameraForward)
        }
        if (frame.ui != null || registeredUi) {
            swapchain.registerUi(this, frame.ui, if (frame.ui == null) 0u else frame.uiFlags)
            registeredUi = frame.ui != null
        }
        state.configure(config.header)
        lastInput = frame.frameId
        if (frame.enabled) state.dispatch(prepare.header)
        checkCallbacks()
    }

    public fun configure(key: ULong, value: ULong = 0uL, ptr: MemorySegment = MemorySegment.NULL) {
        state.requireOpen()
        Arena.ofConfined().use { arena ->
            val desc = FfxConfigureDescFrameGenerationKeyValue.allocate(arena.asAllocateScope()) {
                this.key = key
                u64 = value
                this.ptr = ptr.pointer()
            }
            state.configure(desc.header)
        }
    }

    public fun gpuMemoryUsage(): FsrMemoryUsage = Arena.ofConfined().use { arena ->
        state.requireOpen()
        val scope = arena.asAllocateScope()
        val usage = FfxApiEffectMemoryUsage.allocate(scope)
        val desc = FfxQueryDescFrameGenerationGetGPUMemoryUsage.allocate(scope) {
            gpuMemoryUsageFrameGeneration = usage.ptr()
        }
        state.query(desc.header)
        FsrMemoryUsage(usage.totalUsageInBytes, usage.aliasableUsageInBytes)
    }

    /** Stop presenting and finish the application's GPU work before closing. */
    override fun close() {
        if (!state.live) return
        state.requireOpen()
        val disable = FfxConfigureDescFrameGeneration.allocate(state.scope) {
            swapChain = swapchain.address.pointer()
            frameID = (lastInput + 1).toULong()
        }
        state.configure(disable.header)
        swapchain.waitForPresents()
        if (registeredUi) swapchain.registerUi(this, null, 0u)
        state.close()
        swapchain.released()
        checkCallbacks()
    }
}
