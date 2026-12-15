package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.*
import net.echonolix.caelum.dlss.consts.CSL_REPORT_COUNT
import net.echonolix.caelum.dlss.handles.StreamlineSessionHandle
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.ComPtr
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.dxgi.com.IUnknown
import net.echonolix.caelum.vulkan.handles.VkDevice
import net.echonolix.caelum.vulkan.handles.VkPhysicalDevice
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.StandardCharsets.UTF_16LE
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * One interposer, graphics thread and logical device. Start before creating DXGI/Vulkan objects.
 * Drain the GPU, disable features, [shutdown], release graphics objects, then [close] to unload.
 */
public class StreamlineRuntime private constructor(
    public val backend: SlBackend,
    public val frameGeneration: Boolean,
    public val superResolution: Boolean,
    public val raw: StreamlineRaw,
    internal val arena: Arena,
    internal val session: StreamlineSessionHandle,
    private val symbols: NPointer<CslDispatch>,
    private val cleanup: Cleanup,
) : AutoCloseable {
    private val thread = Thread.currentThread()
    private val token = arena.allocate(CslFrame.layout)
    private var stopped = false
    private var closed = false
    private var bound = false
    private var frame: SlFrame? = null
    internal var reflexActive = false
        private set
    internal var reflexConfigured = false
        private set
    internal var pclConfigured = false
        private set
    internal var generationActive = false
    internal var generationState: SlDlssGState? = null
    internal val constantsData: MemorySegment by lazy(LazyThreadSafetyMode.NONE) { arena.allocate(CslConstants.layout) }
    internal val tagData: MemorySegment by lazy(LazyThreadSafetyMode.NONE) { arena.allocate(CslTag.layout, 16) }
    internal var device: VkDevice? = null
        private set

    public companion object {
        /** The SDK directory is the root of NVIDIA's extracted production release. */
        public fun load(
            bridge: Path,
            sdk: Path,
            dataDirectory: Path,
            backend: SlBackend,
            projectId: UUID,
            engineVersion: String,
            frameGeneration: Boolean = false,
            superResolution: Boolean = false,
        ): StreamlineRuntime = acquire { cleanup ->
            require(bridge.isAbsolute && Files.isRegularFile(bridge)) { "Missing absolute Streamline bridge $bridge" }
            require(projectId != UUID(0, 0)) { "Streamline requires a non-zero project UUID" }
            require(engineVersion.isNotBlank() && '\u0000' !in engineVersion) { "Invalid engine version" }
            NgxOwners.reserve(cleanup, streamline = true)
            val plugins = verifiedPlugins(sdk, frameGeneration, superResolution)
            val data = Files.createDirectories(dataDirectory.toAbsolutePath().normalize())
            require(Files.isWritable(data)) { "Streamline data directory is not writable $data" }
            val arena = Arena.ofConfined()
            cleanup.add(arena::close)
            val raw = StreamlineRaw(SymbolLookup.libraryLookup(bridge.toRealPath(), arena))
            val config = arena.allocate(CslConfig.layout)
            val c = NPointer<CslConfig>(config.address())
            c.projectId = NPointer(arena.allocateFrom(projectId.toString()).address())
            c.engineVersion = NPointer(arena.allocateFrom(engineVersion).address())
            c.pluginPath = NPointer(arena.allocateFrom(plugins.toString(), UTF_16LE).address())
            c.dataPath = NPointer(arena.allocateFrom(data.toString(), UTF_16LE).address())
            c.vulkan = (backend == SlBackend.VULKAN).flag()
            c.frameGeneration = frameGeneration.flag()
            c.superResolution = superResolution.flag()
            val dispatch = arena.allocate(CslDispatch.layout)
            val out = arena.allocate(ADDRESS)
            raw.checked("slInit", raw.open(config, out, dispatch))
            val session = StreamlineSessionHandle(out.takePointer("slInit"))
            cleanup.add { raw.checked("csl_close", raw.close(session)) }
            StreamlineRuntime(backend, frameGeneration, superResolution, raw, arena, session, NPointer(dispatch.address()), cleanup)
        }
    }

    internal fun checkRunning(expected: SlBackend = backend) {
        check(Thread.currentThread() === thread) { "Streamline is confined to its graphics thread" }
        check(!closed && !stopped) { "Streamline has shut down" }
        check(backend == expected) { "Expected $expected Streamline session, got $backend" }
    }

    internal fun checkBound(expected: SlBackend = backend) {
        checkRunning(expected)
        check(bound) { "Set the Streamline device first" }
    }

    internal fun checkCurrent(caller: SlFrame) {
        checkBound()
        check(frame === caller) { "Stale Streamline frame token" }
    }

    /** Create the factory and device through these exports. Proxies already hook new swap chains. */
    public fun d3d12ProcAddress(name: String): MemorySegment {
        checkRunning(SlBackend.D3D12)
        return pointer(when (name) {
            "CreateDXGIFactory" -> symbols.createDXGIFactory._address
            "CreateDXGIFactory1" -> symbols.createDXGIFactory1._address
            "CreateDXGIFactory2" -> symbols.createDXGIFactory2._address
            "D3D12CreateDevice" -> symbols.d3d12CreateDevice._address
            else -> throw IllegalArgumentException("No interposed D3D12 symbol $name")
        })
    }

    public val vkGetInstanceProcAddr: MemorySegment get() {
        checkRunning(SlBackend.VULKAN)
        return pointer(symbols.vkGetInstanceProcAddr._address)
    }

    public val vkGetDeviceProcAddr: MemorySegment get() {
        checkRunning(SlBackend.VULKAN)
        return pointer(symbols.vkGetDeviceProcAddr._address)
    }

    private fun pointer(address: Long): MemorySegment {
        check(address != 0L) { "Missing Streamline dispatch function" }
        return MemorySegment.ofAddress(address).reinterpret(0, arena, null)
    }

    public fun requirements(feature: SlFeature): SlRequirements {
        checkRunning()
        return Arena.ofConfined().use { scope ->
            val out = scope.allocate(CslRequirements.layout)
            raw.checked("slGetFeatureRequirements($feature)", raw.requirements(session, feature.value, out))
            val r = NPointer<CslRequirements>(out.address())
            val tags = array(r.requiredTags._address, r.numRequiredTags, JAVA_INT.byteSize())
            SlRequirements(
                r.flags.toInt(), r.maxNumCPUThreads.toInt(), r.maxNumViewports.toInt(),
                List(r.numRequiredTags.toInt()) { tags.getAtIndex(JAVA_INT, it.toLong()) },
                r.osVersionDetected.read(), r.osVersionRequired.read(), r.driverVersionDetected.read(), r.driverVersionRequired.read(),
                r.vkNumComputeQueuesRequired.toInt(), r.vkNumGraphicsQueuesRequired.toInt(),
                r.vkNumOpticalFlowQueuesRequired.toInt(),
                names(r.vkDeviceExtensions._address, r.vkNumDeviceExtensions),
                names(r.vkInstanceExtensions._address, r.vkNumInstanceExtensions),
                names(r.vkFeatures12._address, r.vkNumFeatures12), names(r.vkFeatures13._address, r.vkNumFeatures13),
            )
        }
    }

    public fun featureVersion(feature: SlFeature): SlFeatureVersion {
        checkRunning()
        return Arena.ofConfined().use { scope ->
            val out = scope.allocate(CslFeatureVersion.layout)
            raw.checked("slGetFeatureVersion($feature)", raw.featureVersion(session, feature.value, out))
            val v = NPointer<CslFeatureVersion>(out.address())
            SlFeatureVersion(v.streamline.read(), v.ngx.read())
        }
    }

    public fun isLoaded(feature: SlFeature): Boolean {
        checkRunning()
        return Arena.ofConfined().use { scope ->
            val out = scope.allocate(JAVA_INT)
            raw.checked("slIsFeatureLoaded($feature)", raw.loaded(session, feature.value, out))
            out.get(JAVA_INT, 0) != 0
        }
    }

    public fun support(feature: SlFeature, adapter: ComRef<*>): SlSupport {
        checkRunning(SlBackend.D3D12)
        return adapter.withCom("IDXGIAdapter") { SlSupport(raw.result("slIsFeatureSupported", raw.support(session, feature.value, it))) }
    }

    public fun support(feature: SlFeature, physicalDevice: VkPhysicalDevice): SlSupport {
        checkRunning(SlBackend.VULKAN)
        return SlSupport(raw.result("slIsFeatureSupported", raw.support(session, feature.value, physicalDevice.address())))
    }

    /** Borrow the device through shutdown. Supply its proxy or the native device. */
    public fun setD3DDevice(device: ComRef<*>): Int {
        checkRunning(SlBackend.D3D12)
        check(!bound)
        return device.withCom("ID3D12Device") {
            val code = raw.result("slSetD3DDevice", raw.setDevice(session, it))
            if (code == 0) bound = true
            code
        }
    }

    /** Both vkCreateInstance and vkCreateDevice must already have gone through this interposer. */
    public fun setVulkanDevice(device: VkDevice): Int {
        checkRunning(SlBackend.VULKAN)
        check(!bound)
        raw.checked("Bind interposed Vulkan device", raw.setDevice(session, device.address()))
        this.device = device
        bound = true
        return 0
    }

    /** Only for a factory, device or swapchain created outside the interposer. Call before first use. */
    public fun <T : IUnknown> upgradeD3D12Interface(base: ComPtr<T>): ComPtr<T> = changeInterface(base, true)

    /** Owns a new COM reference even when the input is already a native interface. */
    public fun <T : IUnknown> nativeD3D12Interface(proxy: ComPtr<T>): ComPtr<T> = changeInterface(proxy, false)

    private fun <T : IUnknown> changeInterface(source: ComPtr<T>, upgrade: Boolean): ComPtr<T> {
        checkRunning(SlBackend.D3D12)
        if (upgrade) require(UPGRADEABLE.matches(source.type.name)) { "Unsupported proxy type ${source.type.name}" }
        return source.withAddress { address ->
            Arena.ofConfined().use { scope ->
                val cell = scope.allocate(ADDRESS)
                if (upgrade) {
                    cell.set(ADDRESS, 0, address)
                    raw.checked("slUpgradeInterface", raw.upgrade(session, cell))
                } else {
                    raw.checked("slGetNativeInterface", raw.native(session, address, cell))
                }
                ComPtr.adopt(cell.takePointer("Streamline COM interface"), source.type)
            }
        }
    }

    public fun setReflex(
        mode: SlReflexMode,
        frameLimitUs: Int = 0,
        useMarkersToOptimize: Boolean = false,
        hotKey: SlHotKey = SlHotKey.PING_MESSAGE,
        idThread: UInt = 0u,
    ): Int {
        checkBound()
        require(frameLimitUs >= 0)
        check(mode != SlReflexMode.OFF || !generationActive) { "Disable DLSS-G before turning Reflex off" }
        return Arena.ofConfined().use { scope ->
            val options = scope.allocate(CslReflexOptions.layout)
            val o = NPointer<CslReflexOptions>(options.address())
            o.mode = mode.value.toUInt()
            o.frameLimitUs = frameLimitUs.toUInt()
            o.useMarkersToOptimize = useMarkersToOptimize.flag()
            o.virtualKey = hotKey.value.toUInt()
            o.idThread = idThread
            val code = raw.result("slReflexSetOptions", raw.reflexOptions(session, options))
            if (code == 0) {
                reflexActive = mode != SlReflexMode.OFF
                reflexConfigured = true
            }
            code
        }
    }

    public fun setPcl(hotKey: SlHotKey = SlHotKey.PING_MESSAGE, idThread: UInt = 0u): Int {
        checkBound()
        val code = raw.result("slPCLSetOptions", raw.pclOptions(session, hotKey.value, idThread.toInt()))
        if (code == 0) pclConfigured = true
        return code
    }

    public fun pclState(): SlPclState {
        checkBound()
        return Arena.ofConfined().use { scope ->
            val out = scope.allocate(JAVA_INT)
            raw.checked("slPCLGetState", raw.pclState(session, out))
            SlPclState(out.get(JAVA_INT, 0))
        }
    }

    /** Only request the full 64-record timing history when collecting diagnostics. */
    public fun reflexState(includeReports: Boolean = false): SlReflexState {
        checkBound()
        return Arena.ofConfined().use { scope ->
            val out = scope.allocate(CslReflexState.layout)
            val count = if (includeReports) CSL_REPORT_COUNT else 0
            val layout = CslReflexReport.layout
            val reports = if (includeReports) scope.allocate(layout, count.toLong()) else MemorySegment.NULL
            raw.checked("slReflexGetState", raw.reflexState(session, out, reports, count))
            val r = NPointer<CslReflexState>(out.address())
            SlReflexState(
                r.lowLatencyAvailable != 0u, r.latencyReportAvailable != 0u, r.statsWindowMessage.toInt(),
                r.flashIndicatorDriverControlled != 0u,
                List(count) { i -> NPointer<CslReflexReport>(reports.address() + i * layout.byteSize()).report() },
            )
        }
    }

    /** One native token per monotonically increasing application frame ID. */
    public fun beginFrame(frameId: Int): SlFrame {
        checkBound()
        val previous = frame
        require(frameId >= 0 && (previous == null || frameId > previous.frameId)) { "Nonmonotonic Streamline frame $frameId" }
        previous?.finish()
        raw.checked("slGetNewFrameToken", raw.begin(session, frameId, token))
        return SlFrame(this, frameId, token).also { frame = it }
    }

    public fun shutdown(): Int {
        checkRunning()
        stopped = true
        return raw.result("slShutdown", raw.shutdown(session))
    }

    override fun close() {
        if (closed) return
        check(Thread.currentThread() === thread) { "Streamline is confined to its graphics thread" }
        closed = true
        cleanup.release()
    }
}

private val UPGRADEABLE = Regex("(ID3D12Device|IDXGIFactory|IDXGISwapChain)[0-9]*")
internal fun Boolean.flag(): UInt = if (this) 1u else 0u
private fun NPointer<CslVersion>.read(): SlVersion = SlVersion(major.toInt(), minor.toInt(), build.toInt())
private fun array(address: Long, count: UInt, stride: Long): MemorySegment {
    if (count == 0u) return MemorySegment.NULL
    check(count <= 4096u && address != 0L) { "Corrupt Streamline requirement array" }
    return MemorySegment.ofAddress(address).reinterpret(count.toLong() * stride)
}

private fun names(address: Long, count: UInt): List<String> {
    val names = array(address, count, ADDRESS.byteSize())
    return List(count.toInt()) {
        val pointer = names.getAtIndex(ADDRESS, it.toLong())
        check(pointer.address() != 0L) { "Null Streamline extension or feature name" }
        pointer.reinterpret(256).getString(0)
    }
}

private fun NPointer<CslReflexReport>.report(): SlReflexReport = SlReflexReport(
    frameID, inputSampleTime, simStartTime, simEndTime, renderSubmitStartTime, renderSubmitEndTime,
    presentStartTime, presentEndTime, driverStartTime, driverEndTime, osRenderQueueStartTime, osRenderQueueEndTime,
    gpuRenderStartTime, gpuRenderEndTime, gpuActiveRenderTimeUs, gpuFrameTimeUs, cameraConstructedTime, crossAdapterCopyTimeUs,
)
