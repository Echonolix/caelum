package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.*
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import java.nio.file.Path
import java.util.Optional

/** Fake COM objects and all SDK symbols are confined to this fixture's shared arena. */
internal class IntelOptionalStubs : AutoCloseable {
    private val com = XessStubs()
    val arena = com.arena
    val device = com.com()
    val other = com.com()
    val queue = com.com("ID3D12CommandQueue", device)
    val list = com.com("ID3D12GraphicsCommandList", device)
    val cache = com.com("ID3D12PipelineLibrary", device)
    val heap = com.com("ID3D12Heap", device)
    val descriptors = com.com("ID3D12DescriptorHeap", device)
    val texture = com.com("ID3D12Resource", device)
    val foreign = com.com("ID3D12Resource", other)
    val factory = com.com("IDXGIFactory6")
    val proxy = com.com("IDXGISwapChain3")
    val desc = arena.allocate(128, 8)
    val releaseCount get() = com.releaseCount
    private val llHandle = arena.allocate(8)
    private val fgHandle = arena.allocate(8)
    private val sleepValues = arena.allocate(XellSleepParams.layout)
    private val init = arena.allocate(XefgD3D12InitParams.layout)
    val saved = NPointer<XefgD3D12InitParams>(init.address())
    private val linker = Linker.nativeLinker()
    private val methods = MethodHandles.lookup()
    private var llCallback = MemorySegment.NULL
    private var fgCallback = MemorySegment.NULL
    val calls = mutableListOf<String>()
    val events = mutableListOf<Pair<Int, Int>>()
    var unsetOut = true
    var llCreateCode = 0
    var fgCreateCode = 0
    var fgDestroyCode = 0
    var fgInitCode = 0
    var fgProxyCode = 0
    var nullProxy = false
    var markerCode = 0
    var numFramesCode = 0
    var frameGenCode = -1122
    var pipelineCode = -9
    var flags = 0
    var blocking = 0.toByte()
    var enabled = false
    var composition = 0
    var interpolated = 0
    var resourceBits = 0L
    var state = 0
    var listBits = 0L
    var lastId = -1
    var viewTail = 0f
    var projectionStart = 0f
    var reset = 0u
    var descriptorOffset = 0
    var textureOffset = 0L
    var bufferOffset = 0L

    fun xell(missing: String? = null): XellRuntime = XellRuntime.open(Path.of("ll-stub"), lookup(IntelApi.XELL, missing))
    fun xefg(missing: String? = null): XefgRuntime = XefgRuntime.open(Path.of("fg-stub"), lookup(IntelApi.XEFG, missing))

    private fun lookup(api: IntelApi, missing: String?) = SymbolLookup { name ->
        if (name == missing) {
            Optional.empty()
        } else {
            val descriptor = api.functions.getValue(name)
            val method = methods.findVirtual(javaClass, name, descriptor.toMethodType()).bindTo(this)
            Optional.of(linker.upcallStub(method, descriptor, arena))
        }
    }

    private fun MemorySegment.returnHandle(value: MemorySegment) {
        val out = reinterpret(ADDRESS.byteSize())
        if (out.get(ADDRESS, 0).address() != 0L) unsetOut = false
        out.set(ADDRESS, 0, value)
    }

    fun xellGetVersion(out: MemorySegment): Int {
        NPointer<XessVersionInfo>(out.address()).minor = 3u
        return 0
    }

    fun xellD3D12CreateContext(device: MemorySegment, out: MemorySegment): Int {
        out.returnHandle(llHandle)
        calls += "ll-create"
        return llCreateCode
    }

    fun xellSetSleepMode(context: MemorySegment, params: MemorySegment): Int {
        sleepValues.copyFrom(params.reinterpret(sleepValues.byteSize()))
        calls += "ll-mode"
        return 0
    }

    fun xellGetSleepMode(context: MemorySegment, params: MemorySegment): Int {
        params.reinterpret(sleepValues.byteSize()).copyFrom(sleepValues)
        return 0
    }

    fun xellSleep(context: MemorySegment, id: Int): Int {
        events += id to -1
        return 0
    }

    fun xellAddMarkerData(context: MemorySegment, id: Int, marker: Int): Int {
        events += id to marker
        return markerCode
    }

    fun xellSetLoggingCallback(context: MemorySegment, level: Int, address: MemorySegment): Int {
        llCallback = address
        return 0
    }

    fun xellGetFramesReports(context: MemorySegment, out: MemorySegment): Int {
        val last = NPointer<XellFrameReportInfo>(out.address())[63L]
        last.m_frame_id = 0xffffffffu
        last.m_present_end_ts = 0xe001020304050607uL
        return 0
    }

    fun xellDestroyContext(context: MemorySegment): Int {
        calls += "ll-destroy"
        return 0
    }

    fun xefgSwapChainGetVersion(out: MemorySegment): Int {
        NPointer<XessVersionInfo>(out.address()).patch = 1u
        return 0
    }

    fun xefgSwapChainD3D12CreateContext(device: MemorySegment, out: MemorySegment): Int {
        calls += "fg-create"
        out.returnHandle(fgHandle)
        return fgCreateCode
    }

    fun xefgSwapChainSetLatencyReduction(context: MemorySegment, ll: MemorySegment): Int {
        calls += "fg-link"
        return if (ll.address() == llHandle.address()) 0 else -15
    }

    fun xefgSwapChainSetLoggingCallback(context: MemorySegment, level: Int, address: MemorySegment, user: MemorySegment): Int {
        fgCallback = address
        return if (user.address() == 0L) 0 else -4
    }

    fun log() {
        val msg = arena.allocateFrom("訊息")
        linker.downcallHandle(llCallback, XellRaw.LOG_CALLBACK_DESCRIPTOR).invokeExact(msg, 2)
        linker.downcallHandle(fgCallback, XefgRaw.LOG_CALLBACK_DESCRIPTOR).invokeExact(msg, 3, MemorySegment.NULL)
        msg.fill(0)
    }

    fun xefgSwapChainD3D12BuildPipelines(context: MemorySegment, library: MemorySegment, wait: Byte, flags: Int): Int {
        this.flags = flags
        blocking = wait
        return 0
    }

    fun xefgSwapChainGetPipelineBuildStatus(context: MemorySegment): Int = pipelineCode

    fun xefgSwapChainGetProperties(context: MemorySegment, out: MemorySegment): Int {
        val props = NPointer<XefgPropertiesInfo>(out.address())
        props.maxSupportedInterpolations = 3u
        props.requiredDescriptorCount = 29u
        props.constantBufferSize = 0xffff0000aaaa3333uL
        return 0
    }

    fun xefgSwapChainD3D12GetProperties(
        context: MemorySegment, params: MemorySegment, width: Int, height: Int, format: Int, out: MemorySegment,
    ): Int {
        if (width != 1920 || height != 1080 || format != 28) return -4
        return xefgSwapChainGetProperties(context, out)
    }

    fun xefgSwapChainD3D12InitFromSwapChainDesc(
        context: MemorySegment, hwnd: MemorySegment, desc: MemorySegment, fullscreen: MemorySegment,
        queue: MemorySegment, factory: MemorySegment, params: MemorySegment,
    ): Int {
        init.copyFrom(params.reinterpret(init.byteSize()))
        calls += "fg-init"
        return if (saved.pApplicationSwapChain._address != 0L) -4 else fgInitCode
    }

    fun xefgSwapChainD3D12InitFromSwapChain(context: MemorySegment, queue: MemorySegment, params: MemorySegment): Int {
        init.copyFrom(params.reinterpret(init.byteSize()))
        calls += "fg-transfer"
        return if (saved.pApplicationSwapChain._address == 0L) -4 else fgInitCode
    }

    fun xefgSwapChainD3D12GetInitializationParameters(context: MemorySegment, out: MemorySegment): Int {
        out.reinterpret(init.byteSize()).copyFrom(init)
        return 0
    }

    fun xefgSwapChainD3D12GetSwapChainPtr(context: MemorySegment, iid: MemorySegment, out: MemorySegment): Int {
        out.returnHandle(if (nullProxy) MemorySegment.NULL else proxy.segment)
        return fgProxyCode
    }

    fun xefgSwapChainSetEnabled(context: MemorySegment, enable: Int): Int {
        calls += "fg-enable-$enable"
        enabled = enable != 0
        return 0
    }

    fun xefgSwapChainSetNumInterpolatedFrames(context: MemorySegment, count: Int): Int {
        interpolated = count
        return numFramesCode
    }

    fun xefgSwapChainSetSceneChangeThreshold(context: MemorySegment, threshold: Float): Int =
        if (threshold == 0.625f) 0 else -4

    fun xefgSwapChainSetUiCompositionState(context: MemorySegment, state: Int): Int {
        composition = state
        return 0
    }

    fun xefgSwapChainD3D12TagFrameResource(context: MemorySegment, list: MemorySegment, id: Int, data: MemorySegment): Int {
        val p = NPointer<XefgD3D12ResourceData>(data.address())
        resourceBits = p.pResource._address
        listBits = list.address()
        state = p.incomingState
        lastId = id
        return 0
    }

    fun xefgSwapChainTagFrameConstants(context: MemorySegment, id: Int, data: MemorySegment): Int {
        val p = NPointer<XefgFrameConstantData>(data.address())
        viewTail = MemorySegment.ofAddress(p.viewMatrix._address).reinterpret(64).getAtIndex(JAVA_FLOAT, 15)
        projectionStart = MemorySegment.ofAddress(p.projectionMatrix._address).reinterpret(64).getAtIndex(JAVA_FLOAT, 0)
        reset = p.resetHistory
        lastId = id
        return 0
    }

    fun xefgSwapChainD3D12SetDescriptorHeap(context: MemorySegment, heap: MemorySegment, offset: Int): Int {
        descriptorOffset = offset
        return 0
    }

    fun xefgSwapChainD3D12UpdateExternalHeapOnResize(
        context: MemorySegment, buffer: MemorySegment, bufferOffset: Long, texture: MemorySegment, textureOffset: Long,
    ): Int {
        this.bufferOffset = bufferOffset
        this.textureOffset = textureOffset
        return 0
    }

    fun xefgSwapChainSetPresentId(context: MemorySegment, id: Int): Int {
        lastId = id
        return 0
    }

    fun xefgSwapChainGetLastPresentStatus(context: MemorySegment, out: MemorySegment): Int {
        val p = NPointer<XefgPresentStatusInfo>(out.address())
        p.framesPresented = if (enabled) 2u else 1u
        p.isFrameGenEnabled = if (enabled) 1u else 0u
        val layout = XefgPresentStatusInfo.layout
        out.reinterpret(layout.byteSize()).set(JAVA_INT, layout.byteOffset(groupElement("frameGenResult")), frameGenCode)
        return 3
    }

    fun xefgSwapChainDestroy(context: MemorySegment): Int {
        calls += "fg-destroy"
        return fgDestroyCode
    }

    override fun close() = com.close()
}
