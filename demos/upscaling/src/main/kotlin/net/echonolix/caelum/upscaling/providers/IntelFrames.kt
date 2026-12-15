package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.xess.*
import java.lang.foreign.MemorySegment

internal class IntelFrames(
    life: Lifetime,
    private val dx: DirectRenderer,
    intelDevice: Boolean,
    hwnd: MemorySegment,
    description: MemorySegment,
    factory: Com,
) : FrameEvents {
    private val log = dx.evidence
    private val options = dx.options
    private val ll: XellD3D12Context
    private val fg: XefgD3D12Context?
    private var active: Boolean? = null
    val proxy: Com?
    private var reports = 0

    init {
        if (!intelDevice && options.generation != Generation.XESS) {
            throw Unsupported("XeLL requires enabled XeSS-FG on a non-Intel adapter")
        }
        val bin = environment("CAELUM_XESS_SDK").resolve("bin")
        val xell = life.own(XellRuntime.load(log.binary("libxell", bin.resolve("libxell.dll"))))
        log.meta("xellVersion", xell.version())
        ll = life.own(xell.createD3D12Context(dx.device))
        if (options.validation) ll.setLoggingCallback(XellLogLevel.DEBUG) { level, text -> log.validation("XeLL [$level] $text") }
        if (options.generation == Generation.XESS) {
            val xefg = life.own(XefgRuntime.load(log.binary("libxess_fg", bin.resolve("libxess_fg.dll"))))
            log.meta("xefgVersion", xefg.version())
            fg = life.own(xefg.createD3D12Context(dx.device))
            if (options.validation) fg.setLoggingCallback(XefgLogLevel.DEBUG) { level, text -> log.validation("XeSS-FG [$level] $text") }
            log.meta("latencyConnection", fg.setLatencyReduction(ll))
            val props = fg.properties()
            log.meta("xefgProperties", props)
            if (options.interpolated > props.maxSupportedInterpolations) {
                throw Unsupported("XeSS-FG allows ${props.maxSupportedInterpolations} interpolated frames")
            }
            val config = XefgInitOptions(maxInterpolatedFrames = options.interpolated, uiMode = XefgUiMode.HUDLESS_UITEXTURE)
            log.meta("xefgInit", fg.initializeFromDescription(hwnd, description, dx.queue, factory, config))
            proxy = life.own(fg.swapChain(Dx.type("IDXGISwapChain3")))
            val params = fg.initParams()
            log.meta("xefgSettings", params)
            check(params.maxInterpolatedFrames >= options.interpolated)
            log.meta("xefgUi", fg.setUiCompositionEnabled(true))
            log.meta("xefgCount", fg.setNumInterpolatedFrames(options.interpolated))
        } else {
            proxy = null
            fg = null
        }
        life.defer {
            disable()
            if (reports > 0) {
                ll.checkFrameComplete()
                val list = ll.frameReports()
                log.meta("xellReports", list.map { report ->
                    listOf(report.frameId, report.simulationStartNs, report.simulationEndNs, report.renderSubmitStartNs,
                        report.renderSubmitEndNs, report.presentStartNs, report.presentEndNs)
                })
            }
        }
    }

    private fun change(enabled: Boolean) {
        if (active == enabled) return
        dx.drain()
        if (!enabled) fg?.setEnabled(false)
        ll.setSleepMode(enabled, if (enabled) options.minimumIntervalUs else 0)
        val policy = ll.sleepMode()
        log.meta("xellSleep-$reports", policy)
        check(policy.enabled == enabled) { "XeLL did not apply the requested mode" }
        if (enabled) fg?.setEnabled(true)
        active = enabled
    }

    fun disable() {
        if (active == true) change(false)
    }

    fun tag(tick: Tick, frame: Frame, images: DirectImages, layers: DirectLayers) {
        val fg = fg ?: return
        if (active != true) return
        fun tag(type: XefgResourceType, texture: Texture) {
            val result = fg.tagFrameResource(frame.id, type, texture.resource, texture.size.width, texture.size.height, DX_READ)
            tick.reports["tag-$type"] = result
        }
        tag(XefgResourceType.DEPTH, images.depth)
        tag(XefgResourceType.MOTION_VECTOR, images.motion)
        tag(XefgResourceType.HUDLESS_COLOR, layers.scene)
        tag(XefgResourceType.UI, layers.ui)
        val camera = Camera(frame)
        tick.reports["constants"] = fg.tagFrameConstants(frame.id, camera.view, camera.projection,
            frame.jitter.x, frame.jitter.y, 1f, 1f, frame.reset, Scene.FRAME_MS)
    }

    override fun mark(tick: Tick, stage: Stage) {
        val id = tick.id
        if (stage == Stage.SLEEP) {
            change(options.featuresEnabled(id))
            tick.reports["xell"] = active
            tick.reports["sleep"] = ll.sleep(id)
            return
        }
        val marker = when (stage) {
            Stage.SUBMIT_START -> XellMarker.RENDERSUBMIT_START
            Stage.SUBMIT_END -> XellMarker.RENDERSUBMIT_END
            else -> XellMarker.valueOf(stage.name)
        }
        tick.reports[stage.name] = ll.marker(id, marker)
        if (stage == Stage.PRESENT_START && fg != null) tick.reports["setPresentId"] = fg.setPresentId(id)
        if (stage == Stage.PRESENT_END) {
            reports++
            if (fg != null) {
                val status = fg.lastPresentStatus()
                tick.reports["lastPresentStatus"] = status.status
                tick.reports["frameGenResult"] = status.frameGenResult
                tick.reports["enabled"] = status.isFrameGenEnabled
                tick.reports["presented"] = status.framesPresented
                check(status.frameGenResult >= 0) { "XeSS-FG present $id returned $status" }
            }
        }
    }
}
