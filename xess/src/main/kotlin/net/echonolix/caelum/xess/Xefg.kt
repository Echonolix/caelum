package net.echonolix.caelum.xess

import net.echonolix.caelum.dxgi.com.ComRef
import java.lang.foreign.SymbolLookup
import java.nio.file.Path

/** Independent, thread-confined handle to Intel's optional libxess_fg.dll. */
public class XefgRuntime private constructor(private val library: IntelOptionalLibrary) : AutoCloseable {
    public val path: Path get() = library.path
    public val raw: XefgRaw = XefgRaw(library)

    public fun version(): XessVersion = readVersion {
        raw.xefgSwapChainGetVersion(it).checkXefg(XefgFunction.xefgSwapChainGetVersion)
    }

    public fun createD3D12Context(device: ComRef<*>): XefgD3D12Context = library.create(
        device,
        { address, out -> raw.xefgSwapChainD3D12CreateContext(address, out).checkXefg(XefgFunction.xefgSwapChainD3D12CreateContext) },
        { raw.xefgSwapChainDestroy(it).checkXefg(XefgFunction.xefgSwapChainDestroy) },
        { XefgD3D12Context(raw, it, device) },
    )

    override fun close(): Unit = library.close()

    public companion object {
        public fun load(path: Path): XefgRuntime = open(path, null)

        internal fun open(path: Path, lookup: SymbolLookup?): XefgRuntime =
            XefgRuntime(IntelOptionalLibrary.load(path, XefgFunction.entries, XefgFunction::descriptor, lookup))
    }
}

/** External memory and pipeline library are borrowed. Offsets are in bytes. */
public data class XefgInitOptions(
    public val flags: Int = 0,
    public val maxInterpolatedFrames: Int = 1,
    public val uiMode: XefgUiMode = XefgUiMode.AUTO,
    public val creationNodeMask: UInt = 0u,
    public val visibleNodeMask: UInt = 0u,
    public val tempBufferHeap: ComRef<*>? = null,
    public val bufferHeapOffset: ULong = 0uL,
    public val tempTextureHeap: ComRef<*>? = null,
    public val textureHeapOffset: ULong = 0uL,
    public val pipelineLibrary: ComRef<*>? = null,
) {
    init {
        require(maxInterpolatedFrames > 0 || maxInterpolatedFrames == XefgRaw.USE_MAX_SUPPORTED_INTERPOLATED_FRAMES) {
            "Specify the number of generated frames or USE_MAX_SUPPORTED_INTERPOLATED_FRAMES"
        }
        require(tempBufferHeap != null || bufferHeapOffset == 0uL) { "Buffer offset requires a heap" }
        require(tempTextureHeap != null || textureHeapOffset == 0uL) { "Texture offset requires a heap" }
    }
}

/** Address snapshots carry no COM ownership and may include a consumed application swap chain. */
public data class XefgSettings(
    public val applicationSwapChainAddress: Long,
    public val flags: Int,
    public val maxInterpolatedFrames: Int,
    public val creationNodeMask: UInt,
    public val visibleNodeMask: UInt,
    public val bufferHeapAddress: Long,
    public val bufferHeapOffset: ULong,
    public val textureHeapAddress: Long,
    public val textureHeapOffset: ULong,
    public val pipelineLibraryAddress: Long,
    public val uiMode: XefgUiMode,
    public val status: Int,
)

public data class XefgProperties(
    public val requiredDescriptorCount: UInt,
    public val tempBufferHeapSize: ULong,
    public val tempTextureHeapSize: ULong,
    public val constantBufferSize: ULong,
    public val maxSupportedInterpolations: Int,
    public val status: Int,
)

/** The query status and per-present interpolation result are separate SDK status codes. */
public data class XefgPresentStatus(
    public val framesPresented: Int,
    public val frameGenResult: Int,
    public val isFrameGenEnabled: Boolean,
    public val status: Int,
)
