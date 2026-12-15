package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.directx.DirectXVersion
import net.echonolix.caelum.directx.api.DirectXApiCatalog
import net.echonolix.caelum.dxgi.api.DxgiApiCatalog
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS

private object D3D12 {
    val catalog = DirectXApiCatalog.profile(DirectXVersion.DIRECT3D_12)
    val dxgi by lazy { DxgiApiCatalog.load() }
    val getDevice = catalog.primary.requireInterface("ID3D12DeviceChild").requireMethod("GetDevice")
    val getDeviceDescriptor = catalog.comMethodDescriptor("ID3D12DeviceChild", "GetDevice")

    fun implements(actual: String, expected: String): Boolean {
        var name: String? = actual
        while (name != null) {
            if (name == expected) return true
            name = if (name.startsWith("IDXGI")) dxgi.interfaceDeclaration(name)?.parent else catalog.interfaceDeclaration(name)?.parent
        }
        return false
    }
}

internal fun <T> ComRef<*>.withComAddress(typeName: String, block: (MemorySegment) -> T): T {
    require(type.name == typeName || D3D12.implements(type.name, typeName)) { "Expected $typeName, got ${type.name}" }
    return if (this is ComPtr<*>) withAddress(block) else block(segment)
}

internal class D3D12Children(device: ComRef<*>, storage: Arena, slotCount: Int) {
    private val iid = ComInterfaces.IUNKNOWN.iid.allocate(storage)
    private val out = storage.allocate(ADDRESS)
    private val identity by lazy(LazyThreadSafetyMode.NONE) {
        device.withComAddress("ID3D12Device") { address ->
            out.set(ADDRESS, 0, MemorySegment.NULL)
            val query = device.method(ComPtr.QUERY_INTERFACE_SLOT, ComPtr.QUERY_INTERFACE_DESCRIPTOR)
            HResult(query.invokeExact(address, iid, out) as Int).check("ID3D12Device.QueryInterface(IUnknown)")
            ComPtr.adopt(out.get(ADDRESS, 0), ComInterfaces.IUNKNOWN).use { it.address }
        }
    }

    // The same wrapper is normally submitted every frame. The cache borrows at most one wrapper
    // per role. Always reacquire its lifecycle lock, even if its COM identity has been checked.
    private val checked = arrayOfNulls<ComRef<*>>(slotCount)

    fun <T> withChild(slot: Int, type: String, child: ComRef<*>?, block: (MemorySegment) -> T): T {
        if (child == null) return block(MemorySegment.NULL)
        return child.withComAddress(type) { address ->
            if (checked[slot] !== child) {
                val owner = identity
                out.set(ADDRESS, 0, MemorySegment.NULL)
                val getDevice = child.method(D3D12.getDevice.slot, D3D12.getDeviceDescriptor)
                HResult(getDevice.invokeExact(address, iid, out) as Int).check("$type.GetDevice")
                ComPtr.adopt(out.get(ADDRESS, 0), ComInterfaces.IUNKNOWN).use {
                    require(it.address == owner) { "$type belongs to another D3D12 device" }
                }
                // A custom ComRef subclass can override currentAddress and switch the pointee.
                checked[slot] = if (child is ComPtr<*> || child.javaClass == ComRef::class.java) child else null
            }
            block(address)
        }
    }
}

/** Managed XeSS D3D12 context. All input COM references are borrowed. */
public class XessD3D12Context internal constructor(
    runtime: XessRuntime, handle: MemorySegment, storage: Arena, public val device: ComRef<*>,
) : XessContext(runtime, handle, storage, XessBackend.D3D12) {
    private val frame = storage.allocate(XessD3D12ExecuteParams.layout)
    private val children = D3D12Children(device, storage, Input.entries.size)

    private enum class Input(val type: String) {
        BUFFER("ID3D12Heap"), TEXTURE("ID3D12Heap"), LIBRARY("ID3D12PipelineLibrary"),
        COMMAND("ID3D12GraphicsCommandList"), COLOR("ID3D12Resource"), VELOCITY("ID3D12Resource"),
        DEPTH("ID3D12Resource"), EXPOSURE("ID3D12Resource"), MASK("ID3D12Resource"),
        OUTPUT("ID3D12Resource"), DESCRIPTOR("ID3D12DescriptorHeap")
    }

    private fun <T> withChild(input: Input, child: ComRef<*>?, block: (MemorySegment) -> T): T =
        children.withChild(input.ordinal, input.type, child, block)

    /** Retain the optional library and pass it with identical flags to [initialize]. */
    public fun buildPipelines(flags: Int = 0, blocking: Boolean = false, pipelineLibrary: ComRef<*>? = null) {
        requireContext()
        withChild(Input.LIBRARY, pipelineLibrary) { library ->
            startBuild(flags, library.address()) {
                raw.xessD3D12BuildPipelines(handle, library, blocking, flags)
                    .checkXess(XessFunction.xessD3D12BuildPipelines)
            }
        }
    }

    /** Wait for prior GPU work before reinitialization. Retain external heaps for the context lifetime. */
    public fun initialize(
        width: Int, height: Int, quality: XessQuality, flags: Int = 0,
        creationNodeMask: UInt = 0u, visibleNodeMask: UInt = 0u,
        tempBufferHeap: ComRef<*>? = null, bufferHeapOffset: ULong = 0uL,
        tempTextureHeap: ComRef<*>? = null, textureHeapOffset: ULong = 0uL,
        pipelineLibrary: ComRef<*>? = null,
    ) {
        requireContext()
        require(tempBufferHeap != null || bufferHeapOffset == 0uL) { "Buffer heap offset requires a heap" }
        require(tempTextureHeap != null || textureHeapOffset == 0uL) { "Texture heap offset requires a heap" }
        Arena.ofConfined().use { scope ->
            val params = scope.allocate(XessD3D12InitParams.layout)
            val p = NPointer<XessD3D12InitParams>(params.address())
            p.outputResolution.setSize(width, height)
            p.qualitySetting = quality
            p.initFlags = flags.toUInt()
            p.creationNodeMask = creationNodeMask
            p.visibleNodeMask = visibleNodeMask
            p.bufferHeapOffset = bufferHeapOffset
            p.textureHeapOffset = textureHeapOffset
            withChild(Input.BUFFER, tempBufferHeap) { buffer ->
                p.pTempBufferHeap = NPointer(buffer.address())
                withChild(Input.TEXTURE, tempTextureHeap) { texture ->
                    p.pTempTextureHeap = NPointer(texture.address())
                    withChild(Input.LIBRARY, pipelineLibrary) { library ->
                        p.pPipelineLibrary = NPointer(library.address())
                        initializeWith(width, height, flags, library.address()) {
                            raw.xessD3D12Init(handle, params).checkXess(XessFunction.xessD3D12Init)
                        }
                    }
                }
            }
        }
    }

    public fun initParams(): XessSettings = Arena.ofConfined().use { scope ->
        requireInitialized()
        val params = scope.allocate(XessD3D12InitParams.layout)
        raw.xessD3D12GetInitParams(handle, params).checkXess(XessFunction.xessD3D12GetInitParams)
        val p = NPointer<XessD3D12InitParams>(params.address())
        XessSettings(
            p.outputResolution.x.toInt(), p.outputResolution.y.toInt(), p.qualitySetting, p.initFlags.toInt(),
            p.creationNodeMask, p.visibleNodeMask, p.pTempBufferHeap._address, p.bufferHeapOffset,
            p.pTempTextureHeap._address, p.textureHeapOffset, p.pPipelineLibrary._address,
        )
    }

    /**
     * Record XeSS work with NON_PIXEL_SHADER_RESOURCE inputs and an UNORDERED_ACCESS output.
     * The optional descriptor heap offset is in bytes. All resources must live to the fence.
     */
    public fun execute(
        commandList: ComRef<*>, color: ComRef<*>, velocity: ComRef<*>, depth: ComRef<*>?, output: ComRef<*>,
        inputWidth: Int, inputHeight: Int, jitterX: Float, jitterY: Float, resetHistory: Boolean,
        exposureScale: Float = 1f, exposureTexture: ComRef<*>? = null, responsiveMask: ComRef<*>? = null,
        origins: XessOrigins = XessOrigins.ZERO, descriptorHeap: ComRef<*>? = null, descriptorHeapOffset: UInt = 0u,
    ): Int {
        validateFrame(inputWidth, inputHeight, jitterX, jitterY, depth != null, exposureTexture != null, responsiveMask != null)
        require((descriptorHeap != null) == enabled(XessInitFlag.EXTERNAL_DESCRIPTOR_HEAP)) {
            "Descriptor heap does not match init flags"
        }
        require(descriptorHeap != null || descriptorHeapOffset == 0u) { "Descriptor offset requires a heap" }
        frame.fill(0)
        val p = NPointer<XessD3D12ExecuteParams>(frame.address())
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
        p.descriptorHeapOffset = descriptorHeapOffset
        return withChild(Input.COMMAND, commandList) { command ->
            withChild(Input.COLOR, color) { colorAddress ->
                p.pColorTexture = NPointer(colorAddress.address())
                withChild(Input.VELOCITY, velocity) { velocityAddress ->
                    p.pVelocityTexture = NPointer(velocityAddress.address())
                    withChild(Input.DEPTH, depth) { depthAddress ->
                        p.pDepthTexture = NPointer(depthAddress.address())
                        withChild(Input.OUTPUT, output) { outputAddress ->
                            p.pOutputTexture = NPointer(outputAddress.address())
                            executeOptional(p, command, exposureTexture, responsiveMask, descriptorHeap)
                        }
                    }
                }
            }
        }
    }

    private fun executeOptional(
        p: NPointer<XessD3D12ExecuteParams>, command: MemorySegment,
        exposure: ComRef<*>?, mask: ComRef<*>?, descriptors: ComRef<*>?,
    ): Int = withChild(Input.EXPOSURE, exposure) { texture ->
        p.pExposureScaleTexture = NPointer(texture.address())
        withChild(Input.MASK, mask) { responsive ->
            p.pResponsivePixelMaskTexture = NPointer(responsive.address())
            withChild(Input.DESCRIPTOR, descriptors) { heap ->
                p.pDescriptorHeap = NPointer(heap.address())
                raw.xessD3D12Execute(handle, command, frame).checkXess(XessFunction.xessD3D12Execute)
            }
        }
    }
}
