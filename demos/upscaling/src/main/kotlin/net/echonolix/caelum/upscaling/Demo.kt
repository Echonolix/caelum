package net.echonolix.caelum.upscaling

import net.echonolix.caelum.dlss.DlssdPreset
import net.echonolix.caelum.upscaling.d3d12.Windows
import net.echonolix.caelum.upscaling.scene.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes

internal class Unavailable(message: String) : Exception(message)
internal class Unsupported(message: String) : Exception(message)

internal fun externalFile(path: Path): Path {
    if (!path.isRegularFile()) throw Unavailable("Missing runtime at $path")
    return path.toAbsolutePath().normalize()
}

internal fun environment(name: String): Path = Path.of(System.getenv(name) ?: throw Unavailable("Set $name"))

internal fun Arena.shader(name: String): MemorySegment {
    val bytes = Path.of(System.getProperty("demoShaders"), name).readBytes()
    return allocate(bytes.size.toLong(), 4L).copyFrom(MemorySegment.ofArray(bytes))
}

/** Temporary native structures and acquired objects live through the last fence.
 * Each successful acquisition installs its own cleanup before the next native call. */
internal class Lifetime : AutoCloseable {
    val arena: Arena = Arena.ofConfined()
    private val actions = ArrayDeque<AutoCloseable>()
    private var closed = false

    fun <T : AutoCloseable> own(resource: T): T {
        check(!closed)
        actions.addFirst(resource)
        return resource
    }

    fun defer(action: () -> Unit) {
        own(AutoCloseable(action))
    }

    override fun close() {
        if (closed) return
        closed = true
        actions.addLast(arena)
        var error: Throwable? = null
        while (actions.isNotEmpty()) {
            try {
                actions.removeFirst().close()
            } catch (e: Throwable) {
                if (error == null) error = e else error.addSuppressed(e)
            }
        }
        error?.let { throw it }
    }
}

internal enum class ReactiveMask { OFF, SDK, MATERIAL }

internal data class Options(
    val backend: Backend,
    val mode: Mode,
    val hidden: Boolean,
    val frames: Int?,
    val initial: Size,
    val quality: Quality,
    val adapter: String?,
    val controlSize: Size?,
    val validation: Boolean,
    val view: View,
    val capture: Boolean,
    val repeat: Int,
    val mask: ReactiveMask,
    val fsrVersion: String?,
    val latency: Latency = Latency.OFF,
    val generation: Generation = Generation.OFF,
    val interpolated: Int = 1,
    val toggle: Boolean = false,
    val hud: Boolean = false,
    val trace: Boolean = false,
    val dynamicTarget: Int = 0,
    val rasterGrid: Int = 1,
    val ray: RayMode = RayMode.OFF,
    val referenceSamples: Int = 64,
    val frameLimit: Int = 0,
    val rayPreset: DlssdPreset = DlssdPreset.DEFAULT,
) {
    init {
        require(frames == null && !hidden || frames != null && frames > 0)
        require(!trace || (!hidden && frames == TRACE_END && !capture && view == View.OUTPUT)) {
            "Window trace needs 160 visible frames in output view without synchronous CPU image verification"
        }
        require(repeat in 1..100 && (repeat == 1 || frames != null))
        require(controlSize == null || mode == Mode.BILINEAR) { "demoInput is only for the bilinear control" }
        val resized = Scene.configuration(96, initial, quality).output
        val pixels = maxOf(initial.width * initial.height, resized.width * resized.height)
        require(rasterGrid in 1..112 && rasterGrid.toLong() * rasterGrid * pixels <= 18_000_000_000L)
        require(referenceSamples in 16..256)
        require(ray == RayMode.DLSSD || rayPreset == DlssdPreset.DEFAULT) { "demoRayPreset requires DLSSD" }
        if (ray != RayMode.OFF) {
            require(latency == Latency.OFF && generation == Generation.OFF && !separateUi && !reactive && rasterGrid == 1)
            require(when (ray) {
                RayMode.RAW -> mode == Mode.NATIVE
                RayMode.DLSSD -> mode == Mode.DLSS
                RayMode.FSR -> backend == Backend.D3D12 && (mode == Mode.NATIVE || mode == Mode.FSR)
                RayMode.OFF -> true
            }) { "Ray mode $ray is incompatible with $backend / $mode" }
        }
        require(frameLimit == 0 || (frameLimit in 20..1000 && latency == Latency.REFLEX)) {
            "demoReflexFps requires Reflex and a frame limit between 20 and 1000"
        }
        require(dynamicTarget == 0 || dynamicTarget in 30..1000 && generation == Generation.DLSS &&
            backend == Backend.D3D12 && interpolated == 1) { "Dynamic DLSS-G requires D3D12 and no fixed multiplier" }
        require(!trace || interpolated <= 5) { "Window traces support up to six displayed frames per submission" }
        require(interpolated in 1..6 && (generation != Generation.OFF || interpolated == 1))
        require(backend == Backend.D3D12 || (latency != Latency.XELL && generation != Generation.XESS)) {
            "XeLL and XeSS-FG require D3D12"
        }
        when (generation) {
            Generation.XESS -> require(latency == Latency.XELL) { "XeSS-FG requires XeLL" }
            Generation.DLSS -> require(latency == Latency.REFLEX) { "DLSS-G requires Reflex" }
            Generation.FSR -> require(latency == Latency.OFF || latency == Latency.ANTILAG)
            Generation.OFF -> Unit
        }
        require(initial.width >= 320 && initial.height >= 180)
        require(mode == Mode.FSR || (!reactive && fsrVersion == null)) { "Reactive masks and FSR version selection require FSR" }
    }

    val reactive get() = mask != ReactiveMask.OFF
    val separateUi get() = hud || trace || generation != Generation.OFF
    val minimumIntervalUs get() = when {
        frameLimit > 0 -> 1_000_000 / frameLimit
        dynamicTarget > 0 -> 1_000_000 / dynamicTarget
        trace -> 1_000_000 / TRACE_FPS
        else -> 0
    }

    fun featuresEnabled(id: Int): Boolean = !toggle || (id >= 16 && id !in 56..71 && id !in 90..103)

    companion object {
        fun read(backend: String): Options {
            fun prop(name: String) = System.getProperty(name)
            val hidden = prop("demoHidden")?.toBooleanStrict() ?: false
            val trace = prop("demoTrace")?.toBooleanStrict() ?: false
            val ray = RayMode.valueOf((prop("demoRay") ?: "off").uppercase())
            // The pinned DLSSD default triggers synchronization errors inside Vulkan Evaluate.
            // Keep both backends on the same tested preset and retain an explicit DEFAULT override.
            val rayPreset = prop("demoRayPreset")?.let { DlssdPreset.valueOf(it.uppercase()) }
                ?: if (ray == RayMode.DLSSD) DlssdPreset.E else DlssdPreset.DEFAULT
            return Options(
                Backend.valueOf(backend.uppercase()), Mode.valueOf((prop("upscaler") ?: "native").uppercase()),
                hidden, prop("demoFrames")?.toInt() ?: if (trace) TRACE_END else if (hidden) 120 else null,
                Size.parse(prop("demoOutput") ?: "1920x1080"),
                Quality.valueOf((prop("demoQuality") ?: "quality").uppercase()),
                prop("demoAdapter"), prop("demoInput")?.let(Size::parse),
                prop("demoValidation")?.toBooleanStrict() ?: false,
                View.valueOf((prop("demoView") ?: "output").uppercase()),
                prop("demoCapture")?.toBooleanStrict() ?: !trace, prop("demoRepeat")?.toInt() ?: 1,
                when (prop("demoReactive")?.lowercase()) {
                    null, "false", "off" -> ReactiveMask.OFF
                    "true", "sdk" -> ReactiveMask.SDK
                    "material" -> ReactiveMask.MATERIAL
                    else -> error("demoReactive must be off, sdk or material")
                }, prop("demoFsrVersion"),
                Latency.valueOf((prop("demoLatency") ?: "off").uppercase()),
                Generation.valueOf((prop("demoFrameGeneration") ?: "off").uppercase()),
                prop("demoInterpolated")?.toInt() ?: 1, prop("demoToggle")?.toBooleanStrict() ?: false,
                prop("demoHud")?.toBooleanStrict() ?: false, trace, prop("demoDynamicFps")?.toInt() ?: 0,
                prop("demoRasterGrid")?.toInt() ?: 1,
                ray,
                prop("demoReferenceSamples")?.toInt() ?: 64,
                prop("demoReflexFps")?.toInt() ?: 0,
                rayPreset,
            )
        }
    }
}

internal interface Renderer {
    val timeline: Timeline
    val hwnd: MemorySegment
    fun pollClose(): Boolean
    fun selectedView(): View
    fun configure(life: Lifetime, config: Configuration): Pass
}

internal interface Pass {
    val input: Size
    fun sample(frame: Int): Jitter
    fun draw(frame: Frame, tick: Tick): Pending
}

internal data class Submission(
    val apiResult: String,
    val fence: Long,
    val present: String,
    val outputId: Long,
    val sampledId: Long,
    val readback: Capture?,
    val gpuNs: Long?,
)

internal fun drive(renderer: Renderer, options: Options, evidence: Evidence) {
    val generationWindow = if (options.generation == Generation.DLSS) renderer.hwnd else null
    if (generationWindow != null && !options.hidden) {
        // DLSS-G may silently suspend interpolation in background windows. Respect a denied request.
        evidence.meta("foregroundRequest", Windows.requestForeground(generationWindow))
    }
    val captureFrames = if (options.ray == RayMode.OFF) Scene.captures else RayScene.captures
    // FSR Vulkan recycles temporary image views on the second dispatch (mask + upscale).
    // Wait for the previous frame's fence before recording the next mask.
    val maxPending = if (options.backend == Backend.VULKAN && options.mask == ReactiveMask.SDK) 1 else IN_FLIGHT
    evidence.meta("maxPendingSubmissions", maxPending)
    var id = 0
    while (options.frames == null || id < options.frames) {
        val config = Scene.configuration(id, options.initial, options.quality)
        Lifetime().use { segment ->
            val pass = renderer.configure(segment, config)
            if (options.mode.accelerated) {
                check(pass.input.width < config.output.width && pass.input.height < config.output.height) {
                    "SDK returned ${pass.input} for ${config.output}"
                }
            }
            println("${options.backend} ${options.mode} ${config.quality}  ${pass.input} -> ${config.output}")
            var trace: WindowTrace? = null
            val pending = ArrayDeque<Pending>(maxPending)
            fun collectOldest() {
                val work = pending.removeFirst()
                evidence.frame(work.frame, work.tick, work.collect())
            }
            do {
                if (pending.size == maxPending) collectOldest()
                if (id > 0 && options.featuresEnabled(id) != options.featuresEnabled(id - 1)) {
                    while (pending.isNotEmpty()) collectOldest()
                }
                if (renderer.pollClose()) {
                    check(options.frames == null) { "Window closed before frame $id" }
                    while (pending.isNotEmpty()) collectOldest()
                    return
                }
                if (options.trace && id == TRACE_START) {
                    while (pending.isNotEmpty()) collectOldest()
                    trace = segment.own(WindowTrace(evidence, renderer.hwnd, config.output, renderer::pollClose))
                }
                trace?.pace()
                val tick = renderer.timeline.start(id)
                tick.trace = trace
                tick.mark(Stage.SLEEP)
                tick.mark(Stage.SIMULATION_START)
                tick.mark(Stage.INPUT_SAMPLE)
                if (generationWindow != null) tick.reports["windowFocused"] = Windows.focused(generationWindow)
                val frame = Frame(id, config, pass.input, pass.sample(id), renderer.selectedView(),
                    options.capture && (id in captureFrames || id == options.frames?.minus(1)), options.reactive, options.separateUi,
                    options.rasterGrid, options.toggle && options.generation != Generation.OFF && id in 56..63)
                tick.mark(Stage.SIMULATION_END)
                tick.mark(Stage.SUBMIT_START)
                try {
                    pending.addLast(pass.draw(frame, tick))
                } catch (failure: Throwable) {
                    // Preserve the recording error before entering native swapchain teardown.
                    evidence.validation("Frame $id failed before collection\n${failure.stackTraceToString()}")
                    throw failure
                }
                tick.checkComplete()
                id++
            } while ((options.frames == null || id < options.frames) &&
                config == Scene.configuration(id, options.initial, options.quality))
            while (pending.isNotEmpty()) collectOldest()
            trace?.finish(renderer::pollClose)
        }
    }
}

internal fun MemorySegment.copyRows(width: Int, rows: Int, pitch: Int): ByteArray {
    require(pitch >= width && byteSize() >= (rows - 1L) * pitch + width)
    val result = ByteArray(Math.multiplyExact(width, rows))
    for (y in 0 until rows) {
        MemorySegment.copy(this, ValueLayout.JAVA_BYTE, y.toLong() * pitch, result, y * width, width)
    }
    return result
}
