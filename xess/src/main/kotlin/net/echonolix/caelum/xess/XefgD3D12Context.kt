package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dxgi.api.DxgiApiCatalog
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*

/**
 * Managed single-threaded XeLL + XeSS-FG timeline. Use the proxy for every DXGI operation.
 * Keep the presenting queue, device and XeLL context alive until after FG destruction.
 */
public class XefgD3D12Context internal constructor(
    private val raw: XefgRaw, private val native: IntelOptionalContext, public val device: ComRef<*>,
) : AutoCloseable {
    public val creationStatus: Int get() = native.creationStatus
    private val handle = native.handle
    private var latency: XellD3D12Context? = null
    private var builtFlags: Int? = null
    private var builtLibrary = 0L
    private var initAttempted = false
    private var options: XefgInitOptions? = null
    private var enabled = false
    private var composeUi = false
    private val constants = native.storage.allocate(XefgFrameConstantData.layout)
    private val resource = native.storage.allocate(XefgD3D12ResourceData.layout)
    private val presentStatus = native.storage.allocate(XefgPresentStatusInfo.layout)
    private var taggedId = 0
    private var tags = 0

    private enum class Role(val type: String) {
        BUFFER("ID3D12Heap"), TEXTURE("ID3D12Heap"), LIBRARY("ID3D12PipelineLibrary"),
        QUEUE("ID3D12CommandQueue"), COMMAND("ID3D12CommandList"), DESCRIPTOR("ID3D12DescriptorHeap"),
    }

    private val children = D3D12Children(device, native.storage, Role.entries.size + XefgResourceType.entries.size)

    private fun <T> withChild(role: Role, child: ComRef<*>?, block: (MemorySegment) -> T): T =
        children.withChild(role.ordinal, role.type, child, block)

    private fun requireInitialized(): XefgInitOptions {
        native.requireOpen()
        return checkNotNull(options) { "Initialize the XeSS-FG proxy swap chain first" }
    }

    public fun setLoggingCallback(level: XefgLogLevel, listener: ((XefgLogLevel, String) -> Unit)?): Int =
        native.logging(listener) { target ->
            raw.xefgSwapChainSetLoggingCallback(handle, level.value, target.fgStub, NULL)
                .checkXefg(XefgFunction.xefgSwapChainSetLoggingCallback)
        }

    /** Connect a live XeLL context on the same device before initializing the swap chain. */
    public fun setLatencyReduction(xell: XellD3D12Context): Int {
        native.requireOpen()
        xell.native.requireOpen()
        check(!initAttempted && latency == null && !xell.connected) { "Connect one XeLL context before initialization" }
        require(xell.native.deviceAddress == native.deviceAddress) { "XeLL and XeSS-FG must use the same D3D12 device" }
        val status = raw.xefgSwapChainSetLatencyReduction(handle, xell.native.handle)
            .checkXefg(XefgFunction.xefgSwapChainSetLatencyReduction)
        latency = xell
        xell.connected = true
        return status
    }

    /** Before initialization only maxSupportedInterpolations is meaningful for this overload. */
    public fun properties(): XefgProperties {
        native.requireOpen()
        return readProperties { raw.xefgSwapChainGetProperties(handle, it).checkXefg(XefgFunction.xefgSwapChainGetProperties) }
    }

    /** Extended query for the required heap and descriptor sizes, valid before or after init. */
    public fun properties(width: Int, height: Int, format: Int, options: XefgInitOptions): XefgProperties {
        native.requireOpen()
        require(width > 0 && height > 0) { "Invalid swap chain extent" }
        return withOptions(options, NULL) { params ->
            readProperties { out ->
                raw.xefgSwapChainD3D12GetProperties(handle, params, width, height, format, out)
                    .checkXefg(XefgFunction.xefgSwapChainD3D12GetProperties)
            }
        }
    }

    private inline fun readProperties(query: (MemorySegment) -> Int): XefgProperties = Arena.ofConfined().use { scope ->
        val out = scope.allocate(XefgPropertiesInfo.layout)
        val status = query(out)
        val p = NPointer<XefgPropertiesInfo>(out.address())
        XefgProperties(
            p.requiredDescriptorCount, p.tempBufferHeapSize, p.tempTextureHeapSize,
            p.constantBufferSize, p.maxSupportedInterpolations.toInt(), status,
        )
    }

    public fun buildPipelines(flags: Int = 0, blocking: Boolean = false, pipelineLibrary: ComRef<*>? = null): Int {
        native.requireOpen()
        check(!initAttempted && builtFlags == null) { "Build XeSS-FG pipelines only once before init" }
        return withChild(Role.LIBRARY, pipelineLibrary) { library ->
            val result = raw.xefgSwapChainD3D12BuildPipelines(handle, library, if (blocking) 1 else 0, flags)
                .checkXefg(XefgFunction.xefgSwapChainD3D12BuildPipelines)
            builtFlags = flags
            builtLibrary = library.address()
            result
        }
    }

    public fun pipelinesReady(): Boolean {
        native.requireOpen()
        check(builtFlags != null && !initAttempted) { "Query XeSS-FG pipeline status between build and init" }
        val code = raw.xefgSwapChainGetPipelineBuildStatus(handle)
        if (code == XefgResult.XEFG_SWAPCHAIN_RESULT_ERROR_OPERATION_IN_PROGRESS.value) return false
        code.checkXefg(XefgFunction.xefgSwapChainGetPipelineBuildStatus)
        return true
    }

    private fun <T> withOptions(options: XefgInitOptions, swapChain: MemorySegment, call: (MemorySegment) -> T): T =
        Arena.ofConfined().use { scope ->
            val params = scope.allocate(XefgD3D12InitParams.layout)
            val p = NPointer<XefgD3D12InitParams>(params.address())
            p.pApplicationSwapChain = NPointer(swapChain.address())
            p.initFlags = options.flags.toUInt()
            p.maxInterpolatedFrames = options.maxInterpolatedFrames.toUInt()
            p.creationNodeMask = options.creationNodeMask
            p.visibleNodeMask = options.visibleNodeMask
            p.bufferHeapOffset = options.bufferHeapOffset
            p.textureHeapOffset = options.textureHeapOffset
            p.uiMode = options.uiMode
            withChild(Role.BUFFER, options.tempBufferHeap) { buffer ->
                p.pTempBufferHeap = NPointer(buffer.address())
                withChild(Role.TEXTURE, options.tempTextureHeap) { texture ->
                    p.pTempTextureHeap = NPointer(texture.address())
                    withChild(Role.LIBRARY, options.pipelineLibrary) { library ->
                        p.pPipelineLibrary = NPointer(library.address())
                        call(params)
                    }
                }
            }
        }

    /** Create the proxy on an HWND with no other swap chain. Pass native DXGI descriptors of the indicated types. */
    public fun initializeFromDescription(
        hwnd: MemorySegment, description: MemorySegment, queue: ComRef<*>, factory: ComRef<*>,
        options: XefgInitOptions = XefgInitOptions(), fullscreenDesc: MemorySegment = NULL,
    ): Int {
        require(hwnd.isNative && hwnd.address() != 0L) { "A valid HWND is required" }
        requireDescriptor(description, "DXGI_SWAP_CHAIN_DESC1")
        if (fullscreenDesc.address() != 0L) requireDescriptor(fullscreenDesc, "DXGI_SWAP_CHAIN_FULLSCREEN_DESC")
        return factory.withComAddress("IDXGIFactory2") { factoryAddress ->
            initialize(queue, options, NULL) { address, params ->
                raw.xefgSwapChainD3D12InitFromSwapChainDesc(handle, hwnd, description, fullscreenDesc, address, factoryAddress, params)
                    .checkXefg(XefgFunction.xefgSwapChainD3D12InitFromSwapChainDesc)
            }
        }
    }

    /**
     * Transfers one detached, uniquely owned swap chain reference into Intel's initialization call.
     * No ComPtr, back buffer or other wrapper may retain this reference. Prefer initializeFromDescription
     * when the application cannot provide a detached address.
     */
    public fun initializeFromSwapChain(
        queue: ComRef<*>, detachedSwapChain: MemorySegment, options: XefgInitOptions = XefgInitOptions(),
    ): Int {
        require(detachedSwapChain.isNative && detachedSwapChain.address() != 0L) { "Expected a detached IDXGISwapChain" }
        return initialize(queue, options, detachedSwapChain) { address, params ->
            raw.xefgSwapChainD3D12InitFromSwapChain(handle, address, params)
                .checkXefg(XefgFunction.xefgSwapChainD3D12InitFromSwapChain)
        }
    }

    private fun initialize(
        queue: ComRef<*>, config: XefgInitOptions, swapChain: MemorySegment, call: (MemorySegment, MemorySegment) -> Int,
    ): Int {
        native.requireOpen()
        checkNotNull(latency) { "Connect XeLL with setLatencyReduction before initializing XeSS-FG" }.native.requireOpen()
        check(!initAttempted) { "A XeSS-FG context supports a single initialization" }
        return withChild(Role.QUEUE, queue) { address ->
            withOptions(config, swapChain) { params ->
                if (builtFlags != null) {
                    val library = NPointer<XefgD3D12InitParams>(params.address()).pPipelineLibrary
                    require(builtFlags == config.flags && builtLibrary == library._address) {
                        "XeSS-FG init and pipeline build must use identical flags and library"
                    }
                }
                initAttempted = true
                val result = call(address, params)
                options = config
                result
            }
        }
    }

    /** Acquires a new COM reference. Release every such reference and all back buffers before destruction. */
    public fun <T : IUnknown> swapChain(type: ComInterface<T>): ComPtr<T> = Arena.ofConfined().use { scope ->
        requireInitialized()
        require(type.name in swapChainNames) { "Expected an IDXGISwapChain interface" }
        val out = scope.allocate(ADDRESS)
        raw.xefgSwapChainD3D12GetSwapChainPtr(handle, type.iid.allocate(scope), out)
            .checkXefg(XefgFunction.xefgSwapChainD3D12GetSwapChainPtr)
        val address = out.get(ADDRESS, 0)
        check(address.address() != 0L) { "XeSS-FG returned a null proxy swap chain" }
        ComPtr.adopt(address, type)
    }

    public fun initParams(): XefgSettings = Arena.ofConfined().use { scope ->
        requireInitialized()
        val out = scope.allocate(XefgD3D12InitParams.layout)
        val status = raw.xefgSwapChainD3D12GetInitializationParameters(handle, out)
            .checkXefg(XefgFunction.xefgSwapChainD3D12GetInitializationParameters)
        val p = NPointer<XefgD3D12InitParams>(out.address())
        XefgSettings(
            p.pApplicationSwapChain._address, p.initFlags.toInt(), p.maxInterpolatedFrames.toInt(),
            p.creationNodeMask, p.visibleNodeMask, p.pTempBufferHeap._address, p.bufferHeapOffset,
            p.pTempTextureHeap._address, p.textureHeapOffset, p.pPipelineLibrary._address, p.uiMode, status,
        )
    }

    public fun setEnabled(enabled: Boolean): Int {
        requireInitialized()
        if (enabled) check(checkNotNull(latency).sleepMode().enabled) { "Enable XeLL before enabling XeSS-FG" }
        return changeMode(enabled)
    }

    // Teardown must stop interpolation before reporting a pending callback error.
    private fun changeMode(enabled: Boolean): Int {
        val status = raw.xefgSwapChainSetEnabled(handle, if (enabled) 1 else 0)
            .checkXefg(XefgFunction.xefgSwapChainSetEnabled)
        this.enabled = enabled
        checkNotNull(latency).interpolationEnabled = enabled
        tags = 0
        return status
    }

    public fun setSceneChangeThreshold(threshold: Float): Int {
        native.requireOpen()
        require(threshold in 0f..1f) { "Scene change threshold must be in [0, 1]" }
        return raw.xefgSwapChainSetSceneChangeThreshold(handle, threshold)
            .checkXefg(XefgFunction.xefgSwapChainSetSceneChangeThreshold)
    }

    public fun setNumInterpolatedFrames(count: Int): Int {
        val configured = requireInitialized().maxInterpolatedFrames
        val max = if (configured == XefgRaw.USE_MAX_SUPPORTED_INTERPOLATED_FRAMES) initParams().maxInterpolatedFrames else configured
        require(count in 1..max) { "Expected between 1 and $max interpolated frames" }
        val result = raw.xefgSwapChainSetNumInterpolatedFrames(handle, count)
        // Intel disables interpolation on a non-argument error. The proxy may still present application frames.
        if (result < 0 && result != XefgResult.XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_ARGUMENT.value) {
            enabled = false
            latency?.interpolationEnabled = false
        }
        return result.checkXefg(XefgFunction.xefgSwapChainSetNumInterpolatedFrames)
    }

    public fun setUiCompositionEnabled(enabled: Boolean): Int {
        requireInitialized()
        val state = if (enabled) XefgUiCompositionState.ENABLED else XefgUiCompositionState.DISABLED
        val result = raw.xefgSwapChainSetUiCompositionState(handle, state.value)
            .checkXefg(XefgFunction.xefgSwapChainSetUiCompositionState)
        composeUi = enabled
        return result
    }

    /** Provide a shader-visible CBV/SRV/UAV heap before each present when the corresponding init flag is set. */
    public fun setDescriptorHeap(heap: ComRef<*>, offsetInBytes: UInt = 0u): Int {
        val config = requireInitialized()
        check(config.flags and XefgInitFlag.XEFG_EXTERNAL_DESCRIPTOR_HEAP.value != 0) { "External descriptor heap flag is missing" }
        return withChild(Role.DESCRIPTOR, heap) { address ->
            raw.xefgSwapChainD3D12SetDescriptorHeap(handle, address, offsetInBytes.toInt())
                .checkXefg(XefgFunction.xefgSwapChainD3D12SetDescriptorHeap)
        }
    }

    /** Stage borrowed heaps for the next proxy ResizeBuffers call. Keep both generations alive until it returns. */
    public fun updateExternalHeapOnResize(
        bufferHeap: ComRef<*>?, bufferHeapOffset: ULong, textureHeap: ComRef<*>?, textureHeapOffset: ULong,
    ): Int {
        requireInitialized()
        require(bufferHeap != null || bufferHeapOffset == 0uL) { "Buffer offset requires a heap" }
        require(textureHeap != null || textureHeapOffset == 0uL) { "Texture offset requires a heap" }
        return withChild(Role.BUFFER, bufferHeap) { buffer ->
            withChild(Role.TEXTURE, textureHeap) { texture ->
                raw.xefgSwapChainD3D12UpdateExternalHeapOnResize(
                    handle, buffer, bufferHeapOffset.toLong(), texture, textureHeapOffset.toLong(),
                ).checkXefg(XefgFunction.xefgSwapChainD3D12UpdateExternalHeapOnResize)
            }
        }
    }

    private fun requireFrame(id: Int) {
        requireInitialized()
        checkNotNull(latency).requireFrame(id)
        if (id != taggedId) {
            tags = 0
            taggedId = id
        }
    }

    /** ONLY_NOW records a copy on commandList. Otherwise the resource must remain unchanged through Present. */
    public fun tagFrameResource(
        id: Int, type: XefgResourceType, resource: ComRef<*>?, width: Int, height: Int, incomingState: Int,
        commandList: ComRef<*>? = null, validity: XefgResourceValidity = XefgResourceValidity.UNTIL_NEXT_PRESENT,
        baseX: Int = 0, baseY: Int = 0,
    ): Int {
        requireFrame(id)
        require(type != XefgResourceType.RES_COUNT && validity != XefgResourceValidity.RV_COUNT) { "Invalid XeSS-FG resource tag" }
        require(resource != null || type == XefgResourceType.BACKBUFFER) { "Only a back buffer region tag may omit the resource" }
        require(commandList != null || validity != XefgResourceValidity.ONLY_NOW) { "ONLY_NOW requires a recording command list" }
        require(baseX >= 0 && baseY >= 0) { "Resource origin must be non-negative" }
        val p = NPointer<XefgD3D12ResourceData>(this.resource.address())
        p.type = type
        p.validity = validity
        p.resourceBase.x = baseX.toUInt()
        p.resourceBase.y = baseY.toUInt()
        p.resourceSize.setSize(width, height)
        p.incomingState = incomingState
        return withChild(Role.COMMAND, commandList) { list ->
            children.withChild(Role.entries.size + type.ordinal, "ID3D12Resource", resource) { address ->
                p.pResource = NPointer(address.address())
                val code = raw.xefgSwapChainD3D12TagFrameResource(handle, list, id, this.resource)
                    .checkXefg(XefgFunction.xefgSwapChainD3D12TagFrameResource)
                tags = tags or (1 shl type.value)
                code
            }
        }
    }

    /** Both matrices are row-major, contain exactly 16 floats and exclude projection jitter. Frame time is in ms. */
    public fun tagFrameConstants(
        id: Int, viewMatrix: FloatArray, projectionMatrix: FloatArray, jitterX: Float, jitterY: Float,
        motionVectorScaleX: Float, motionVectorScaleY: Float, resetHistory: Boolean, frameRenderTime: Float = 0f,
    ): Int {
        requireFrame(id)
        require(viewMatrix.size == 16 && projectionMatrix.size == 16) { "XeSS-FG requires two 4x4 matrices" }
        require(jitterX in -0.5f..0.5f && jitterY in -0.5f..0.5f) { "XeSS-FG jitter must be in [-0.5, 0.5]" }
        require(frameRenderTime.isFinite() && frameRenderTime >= 0f) { "Frame time must be non-negative milliseconds" }
        MemorySegment.copy(viewMatrix, 0, constants, JAVA_FLOAT, viewOffset, 16)
        MemorySegment.copy(projectionMatrix, 0, constants, JAVA_FLOAT, projectionOffset, 16)
        val p = NPointer<XefgFrameConstantData>(constants.address())
        p.jitterOffsetX = jitterX
        p.jitterOffsetY = jitterY
        p.motionVectorScaleX = motionVectorScaleX
        p.motionVectorScaleY = motionVectorScaleY
        p.resetHistory = if (resetHistory) 1u else 0u
        p.frameRenderTime = frameRenderTime
        val code = raw.xefgSwapChainTagFrameConstants(handle, id, constants)
            .checkXefg(XefgFunction.xefgSwapChainTagFrameConstants)
        tags = tags or CONSTANTS_TAG
        return code
    }

    /** Call after XeLL PRESENT_START and immediately before proxy Present. */
    public fun setPresentId(id: Int): Int {
        val config = requireInitialized()
        checkNotNull(latency).requireFrame(id, presenting = true)
        if (enabled) {
            var required = CONSTANTS_TAG or (1 shl XefgResourceType.DEPTH.value) or (1 shl XefgResourceType.MOTION_VECTOR.value)
            if (composeUi) {
                val mode = config.uiMode
                if (mode == XefgUiMode.HUDLESS_UITEXTURE || mode == XefgUiMode.BACKBUFFER_HUDLESS ||
                    mode == XefgUiMode.BACKBUFFER_HUDLESS_UITEXTURE) required = required or (1 shl XefgResourceType.HUDLESS_COLOR.value)
                if (mode == XefgUiMode.HUDLESS_UITEXTURE || mode == XefgUiMode.BACKBUFFER_UITEXTURE ||
                    mode == XefgUiMode.BACKBUFFER_HUDLESS_UITEXTURE) required = required or (1 shl XefgResourceType.UI.value)
            }
            check(taggedId == id && tags and required == required) { "Missing XeSS-FG frame resources or constants for ID ${id.toUInt()}" }
        }
        val result = raw.xefgSwapChainSetPresentId(handle, id).checkXefg(XefgFunction.xefgSwapChainSetPresentId)
        tags = 0
        return result
    }

    /** Call after the actual proxy Present. A warning or reset can legitimately yield only one queued frame. */
    public fun lastPresentStatus(): XefgPresentStatus {
        requireInitialized()
        presentStatus.fill(0)
        val status = raw.xefgSwapChainGetLastPresentStatus(handle, presentStatus)
            .checkXefg(XefgFunction.xefgSwapChainGetLastPresentStatus)
        val p = NPointer<XefgPresentStatusInfo>(presentStatus.address())
        // Preserve any unknown future result even though the generated field is a named enum.
        return XefgPresentStatus(
            p.framesPresented.toInt(), presentStatus.get(JAVA_INT, resultOffset), p.isFrameGenEnabled != 0u, status,
        )
    }

    /** Wait for GPU completion and release proxy references first. A failed destroy can be retried. */
    override fun close(): Unit = native.close {
        if (enabled) changeMode(false)
        raw.xefgSwapChainDestroy(handle).checkXefg(XefgFunction.xefgSwapChainDestroy)
        latency?.connected = false
        latency = null
    }

    private companion object {
        const val CONSTANTS_TAG = 1 shl 8
        val viewOffset = XefgFrameConstantData.layout.byteOffset(groupElement("viewMatrix"))
        val projectionOffset = XefgFrameConstantData.layout.byteOffset(groupElement("projectionMatrix"))
        val resultOffset = XefgPresentStatusInfo.layout.byteOffset(groupElement("frameGenResult"))
        val swapChainNames = setOf("IDXGISwapChain", "IDXGISwapChain1", "IDXGISwapChain2", "IDXGISwapChain3", "IDXGISwapChain4")
        val dxgi by lazy { DxgiApiCatalog.load() }

        fun requireDescriptor(segment: MemorySegment, name: String) {
            val bytes = checkNotNull(dxgi.requireRecord(name).size)
            require(segment.isNative && segment.address() != 0L && segment.byteSize() >= bytes) { "Expected $name ($bytes bytes)" }
        }
    }
}
