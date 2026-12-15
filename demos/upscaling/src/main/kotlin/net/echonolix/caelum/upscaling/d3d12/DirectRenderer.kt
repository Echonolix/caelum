package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.directx.demo.Win32DemoWindow
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.upscaling.providers.*
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.lang.foreign.MemorySegment.NULL

internal class DirectRenderer(
    life: Lifetime,
    val options: Options,
    val evidence: Evidence,
) : Renderer {
    val sl = if (options.latency == Latency.REFLEX) Streamline(life, evidence) else null
    init {
        Windows.usePhysicalPixels(life)
    }
    private val window = life.own(Win32DemoWindow("Caelum · D3D12", options.initial.width, options.initial.height, options.hidden))
    override val hwnd: MemorySegment get() = window.hwnd
    val adapter: Com
    val device: Com
    val queue: Com
    val swapchain: Com
    val intelFrames: IntelFrames?
    val amdProxy: net.echonolix.caelum.fsr.FsrD3D12Swapchain?
    val list: Com
    override val timeline: Timeline
    private var vendor = 0
    private val allocators: List<Com>
    private val busy = LongArray(IN_FLIGHT)
    private val timestamps: Timestamps
    private val fence: Com
    private val event: MemorySegment
    private val info: Com?
    private var issued = 0L
    private var completed = 0L
    private var output = options.initial
    private var view = options.view
    private val deviceName: String
    private lateinit var caption: String
    private val provider: D3DProvider?

    init {
        val arena = life.arena
        Windows.resize(window.hwnd, output.width, output.height)
        if (options.validation) {
            val debug = arena.create("ID3D12Debug") { iid, out ->
                val status = Dx.call("D3D12GetDebugInterface", iid, out)
                if (status < 0) throw Unavailable("D3D12 debug layer ${HResult(status)}")
                status
            }
            debug.use { it.call("EnableDebugLayer") }
        }
        evidence.meta("validation", if (options.validation) "D3D12 debug layer" else "disabled")
        val factory = life.own(arena.create("IDXGIFactory6") { iid, out ->
            Dx.create(sl?.api?.d3d12ProcAddress("CreateDXGIFactory2"), "CreateDXGIFactory2",
                if (options.validation) 1 else 0, iid, out)
        })
        val selected = chooseAdapter(factory, options.adapter)
        adapter = life.own(selected.first)
        deviceName = selected.second
        sl?.probe(adapter, false)
        device = life.own(arena.create("ID3D12Device") { iid, out ->
            Dx.create(sl?.api?.d3d12ProcAddress("D3D12CreateDevice"), "D3D12CreateDevice",
                adapter.segment, 0xb000, iid, out)
        })
        if (sl != null) {
            life.defer { sl.shutdown() }
            evidence.meta("slSetD3DDevice", sl.api.setD3DDevice(device).slCheck("slSetD3DDevice"))
            sl.probe(adapter, true)
        }
        info = if (options.validation) life.own(device.queryInterface(Dx.type("ID3D12InfoQueue"))) else null
        life.defer {
            val removed = device.call("GetDeviceRemovedReason") as Int
            evidence.meta("deviceRemovedReason", HResult(removed).toString())
            if (options.validation) {
                device.queryInterface(Dx.type("ID3D12DebugDevice")).use {
                    it.succeed("ReportLiveDeviceObjects", 2 or 4) // DETAIL | IGNORE_INTERNAL
                }
                checkMessages()
            }
            HResult(removed).check("GetDeviceRemovedReason")
        }
        checkFormats()
        val desc = arena.record("D3D12_COMMAND_QUEUE_DESC")
        queue = life.own(arena.create("ID3D12CommandQueue") { iid, out ->
            device.call("CreateCommandQueue", desc.memory, iid, out) as Int
        })
        timestamps = Timestamps(life, device, queue, evidence)
        allocators = List(IN_FLIGHT) {
            life.own(arena.create("ID3D12CommandAllocator") { iid, out ->
                device.call("CreateCommandAllocator", 0, iid, out) as Int
            })
        }
        list = life.own(arena.create("ID3D12GraphicsCommandList") { iid, out ->
            device.call("CreateCommandList", 0, 0, allocators.first().segment, NULL, iid, out) as Int
        })
        list.succeed("Close")
        fence = life.own(arena.create("ID3D12Fence") { iid, out ->
            device.call("CreateFence", 0L, 0, iid, out) as Int
        })
        event = Windows.event()
        life.defer { Windows.close(event) }

        val chain = arena.record("DXGI_SWAP_CHAIN_DESC1") {
            i("Width", output.width)
            i("Height", output.height)
            i("Format", DX_RGBA8)
            child("SampleDesc", "DXGI_SAMPLE_DESC").i("Count", 1)
            i("BufferUsage", 0x20)
            i("BufferCount", 2)
            i("SwapEffect", 4) // FLIP_DISCARD
        }
        intelFrames = if (options.latency == Latency.XELL) {
            IntelFrames(life, this, vendor == 0x8086, window.hwnd, chain.memory, factory)
        } else null
        amdProxy = if (options.generation == Generation.FSR) {
            val backend = loadGeneration(life, evidence).d3d12(device)
            backend.recordVersions(evidence)
            life.own(backend.createSwapchainForHwnd(factory, queue, hwnd, chain.memory))
        } else null
        swapchain = intelFrames?.proxy ?: amdProxy?.swapchain ?: run {
            val ptr = arena.allocate(ADDRESS)
            factory.succeed("CreateSwapChainForHwnd", queue.segment, window.hwnd, chain.memory, NULL, NULL, ptr)
            ComPtr.adopt(ptr.get(ADDRESS, 0), Dx.type("IDXGISwapChain1")).use {
                life.own(it.queryInterface(Dx.type("IDXGISwapChain3")))
            }
        }
        factory.succeed("MakeWindowAssociation", window.hwnd, 2)
        if (sl != null) life.defer { sl.shutdown() }
        timeline = Timeline(when (options.latency) {
            Latency.OFF -> null
            Latency.ANTILAG -> antiLag(life, this)
            Latency.XELL -> checkNotNull(intelFrames)
            Latency.REFLEX -> checkNotNull(sl)
        })
        provider = d3dProvider(this, life)
        life.defer { drain() }
    }

    private fun chooseAdapter(factory: Com, desired: String?): Pair<Com, String> = Arena.ofConfined().use useAdapter@{ arena ->
        val type = Dx.type("IDXGIAdapter1")
        val iid = type.iid.allocate(arena)
        val ptr = arena.allocate(ADDRESS)
        val desc = arena.record("DXGI_ADAPTER_DESC1")
        val matches = desired?.lowercase()?.removePrefix("0x")?.replace(":", "")?.replace("-", "")
        var index = 0
        while (true) {
            val status = factory.call("EnumAdapterByGpuPreference", index++, 2, iid, ptr) as Int
            if (status == HResult.DXGI_ERROR_NOT_FOUND.value) break
            HResult(status).check("EnumAdapterByGpuPreference")
            ComPtr.adopt(ptr.get(ADDRESS, 0), type).use { candidate ->
                candidate.succeed("GetDesc1", desc.memory)
                val luid = desc.long("AdapterLuid").toHexString()
                if (desc.int("Flags") and 2 == 0 && (matches == null || luid == matches)) {
                    val name = desc.address("Description").asSlice(0, 256).getString(0, Charsets.UTF_16LE)
                    val driver = arena.allocate(JAVA_LONG)
                    val version = candidate.call("CheckInterfaceSupport", Dx.type("IDXGIDevice").iid.allocate(arena), driver) as Int
                    val bits = driver.get(JAVA_LONG, 0)
                    evidence.meta("driver", if (version < 0) "unknown" else
                        listOf(48, 32, 16, 0).joinToString(".") { ((bits ushr it) and 65535).toString() })
                    evidence.meta("gpu", name)
                    evidence.meta("luid", luid)
                    vendor = desc.int("VendorId")
                    evidence.meta("vendorId", vendor.toHexString())
                    evidence.meta("deviceId", desc.int("DeviceId").toHexString())
                    return@useAdapter candidate.copy() to name
                }
            }
        }
        throw Unsupported("No hardware DXGI adapter for ${desired ?: "high performance"}")
    }

    private fun checkFormats() = Arena.ofConfined().use { arena ->
        val model = arena.record("D3D12_FEATURE_DATA_SHADER_MODEL")
        for (sm in 0x68 downTo 0x60) {
            model.i("HighestShaderModel", sm)
            if ((device.call("CheckFeatureSupport", 7, model.memory, model.size.toInt()) as Int) >= 0) {
                val actual = model.int("HighestShaderModel")
                evidence.meta("shaderModel", "${actual shr 4}.${actual and 15}")
                val minimum = when (options.ray) {
                    RayMode.OFF -> 0x60
                    RayMode.FSR -> 0x66
                    else -> 0x65
                }
                if (actual < minimum) throw Unsupported("Shader model 6.${minimum and 15} required")
                break
            }
            if (sm == 0x60) throw Unsupported("Cannot query shader model 6.0")
        }
        if (options.ray != RayMode.OFF) {
            val features = arena.record("D3D12_FEATURE_DATA_D3D12_OPTIONS5")
            val hr = device.call("CheckFeatureSupport", 27, features.memory, features.size.toInt()) as Int
            val tier = if (hr < 0) 0 else features.int("RaytracingTier")
            evidence.meta("raytracingTier", tier)
            if (tier < 11) throw Unsupported("Inline ray queries require DXR tier 1.1")
        }
        val support = arena.record("D3D12_FEATURE_DATA_FORMAT_SUPPORT")
        for ((format, required) in mapOf(
            DX_RGBA16F to (0x4000 or 0x100 or 0x2000000), DX_RG16F to (0x4000 or 0x100),
            DX_D32 to 0x10000, DX_R32F to (0x4000 or 0x100), DX_RGBA8 to 0x4000,
        )) {
            support.i("Format", format)
            device.succeed("CheckFeatureSupport", 3, support.memory, support.size.toInt())
            if (support.int("Support1") and required != required ||
                (format == DX_RGBA16F && support.int("Support2") and 128 == 0) ||
                (options.ray != RayMode.OFF && (format == DX_RG16F || format == DX_R32F) &&
                    (support.int("Support1") and 0x2000000 == 0 || support.int("Support2") and 128 == 0)) ||
                (options.ray == RayMode.FSR && format == DX_RGBA16F && support.int("Support2") and 64 == 0)) {
                throw Unsupported("Missing D3D12 format support for $format")
            }
        }
    }

    private fun checkMessages() {
        val queue = info ?: return
        val count = queue.call("GetNumStoredMessagesAllowedByRetrievalFilter") as Long
        if (count == 0L) return
        Arena.ofConfined().use { arena ->
            val bytes = arena.allocate(JAVA_LONG)
            val type = Dx.record("D3D12_MESSAGE")
            for (i in 0L until count) {
                queue.succeed("GetMessageA", i, NULL, bytes)
                val msg = Record(arena.allocate(bytes.get(JAVA_LONG, 0), 8), type)
                queue.succeed("GetMessageA", i, msg.memory, bytes)
                val text = msg.pointer("pDescription").reinterpret(msg.long("DescriptionByteLength")).getString(0)
                val level = msg.int("Severity")
                val id = msg.int("ID")
                // Only the device, its info queue and the debug interface are held at final reporting.
                val expectedDevice = id == 274 && text.contains("Live ID3D12Device") && text.contains("Refcount: 3")
                val unexpectedLiveObject = text.startsWith("Live ID3D12") && !expectedDevice
                evidence.validation("D3D12 [$level/$id] $text", level <= 1 || unexpectedLiveObject,
                    level == 2 && !expectedDevice)
            }
            queue.call("ClearStoredMessages")
        }
    }

    fun begin(tick: Tick? = null) {
        val slot = tick?.slot ?: 0
        check(busy[slot] <= completed) { "D3D12 allocator $slot still in flight" }
        val allocator = allocators[slot]
        allocator.succeed("Reset")
        list.succeed("Reset", allocator.segment, NULL)
        if (tick != null) timestamps.begin(list, slot)
    }

    fun submit(tick: Tick? = null): Pair<Long, String> {
        if (tick != null) timestamps.end(list, tick.slot)
        list.succeed("Close")
        Arena.ofConfined().use { queue.call("ExecuteCommandLists", 1, it.allocateFrom(ADDRESS, list.segment)) }
        val status: Int
        try {
            tick?.mark(Stage.SUBMIT_END)
            tick?.mark(Stage.PRESENT_START)
            status = if (tick != null) swapchain.call("Present", if (options.hidden || options.generation == Generation.DLSS) 0 else 1, 0) as Int else 0
            tick?.mark(Stage.PRESENT_END)
        } finally {
            queue.succeed("Signal", fence.segment, issued + 1)
            busy[tick?.slot ?: 0] = ++issued
        }
        if (tick == null) drain()
        HResult(status).check("Present")
        return issued to when (status) {
            0 -> "presented"
            0x087a0001 -> "occluded"
            else -> HResult(status).toString()
        }
    }

    fun collect(arena: Arena, tick: Tick, value: Long): Long {
        check(busy[tick.slot] == value)
        awaitFence(value)
        return timestamps.read(arena, tick.slot)
    }

    private fun awaitFence(target: Long) {
        if (completed >= target) return
        var value = fence.call("GetCompletedValue") as Long
        if (value >= 0 && value < target) {
            fence.succeed("SetEventOnCompletion", target, event)
            Windows.waitFor(event)
            value = fence.call("GetCompletedValue") as Long
        }
        check(value in target..issued) { "Fence completed at $value expected at least $target" }
        completed = value
    }

    fun drain() {
        awaitFence(issued)
        checkMessages()
    }

    override fun pollClose(): Boolean = window.pollCloseRequested() || (!options.hidden && Windows.keyDown(0x1b))

    override fun selectedView(): View {
        if (!options.hidden) {
            for (candidate in View.entries) {
                if (Windows.keyDown(0x31 + candidate.ordinal) && candidate != view) {
                    view = candidate
                    Windows.title(window.hwnd, "$caption · $view")
                }
            }
        }
        return view
    }

    override fun configure(life: Lifetime, config: Configuration): Pass {
        if (output != config.output) {
            drain()
            output = config.output
            Windows.resize(window.hwnd, output.width, output.height)
            swapchain.succeed("ResizeBuffers", 2, output.width, output.height, DX_RGBA8, 0)
        }
        val effect = provider?.configure(life, config)
        val input = effect?.input ?: config.controlInput(options.mode, options.controlSize)
        caption = "Caelum · D3D12 · $deviceName · ${effect?.label ?: options.mode}${if (options.ray == RayMode.OFF) "" else " + ${options.ray}"} · ${config.quality} · $input → $output"
        Windows.title(window.hwnd, "$caption · $view")
        return DirectPass(life, this, config, input, effect).also {
            life.defer {
                drain()
                intelFrames?.disable()
                sl?.endPass()
            }
        }
    }
}
