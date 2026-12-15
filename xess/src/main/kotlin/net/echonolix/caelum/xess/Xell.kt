package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.SymbolLookup
import java.nio.file.Path

/** Independent, thread-confined handle to Intel's optional libxell.dll. */
public class XellRuntime private constructor(private val library: IntelOptionalLibrary) : AutoCloseable {
    public val path: Path get() = library.path
    public val raw: XellRaw = XellRaw(library)

    public fun version(): XessVersion = readVersion { raw.xellGetVersion(it).checkXell(XellFunction.xellGetVersion) }

    public fun createD3D12Context(device: ComRef<*>): XellD3D12Context = library.create(
        device,
        { address, out -> raw.xellD3D12CreateContext(address, out).checkXell(XellFunction.xellD3D12CreateContext) },
        { raw.xellDestroyContext(it).checkXell(XellFunction.xellDestroyContext) },
        { XellD3D12Context(raw, it, device) },
    )

    override fun close(): Unit = library.close()

    public companion object {
        public fun load(path: Path): XellRuntime = open(path, null)

        internal fun open(path: Path, lookup: SymbolLookup?): XellRuntime =
            XellRuntime(IntelOptionalLibrary.load(path, XellFunction.entries, XellFunction::descriptor, lookup))
    }
}

public data class XellSleepMode(public val enabled: Boolean, public val minimumIntervalUs: Int, public val boost: Boolean)

public data class XellFrameReport(
    public val frameId: Int,
    public val simulationStartNs: ULong,
    public val simulationEndNs: ULong,
    public val renderSubmitStartNs: ULong,
    public val renderSubmitEndNs: ULong,
    public val presentStartNs: ULong,
    public val presentEndNs: ULong,
)

/**
 * One render-thread timeline. Continue sleeping and marking frames even in pass-through mode.
 * On non-Intel hardware a requested sleep mode only takes effect with active XeSS-FG interpolation.
 */
public class XellD3D12Context internal constructor(
    private val raw: XellRaw, internal val native: IntelOptionalContext, public val device: ComRef<*>,
) : AutoCloseable {
    private var started = false
    private var currentId = 0
    private var markers = 0
    internal var connected = false
    internal var interpolationEnabled = false

    public fun setLoggingCallback(level: XellLogLevel, listener: ((XellLogLevel, String) -> Unit)?): Int =
        native.logging(listener) { target ->
            raw.xellSetLoggingCallback(native.handle, level.value, target.stub).checkXell(XellFunction.xellSetLoggingCallback)
        }

    /** Drain outstanding GPU work before changing mode. Boost is reserved in this SDK. */
    public fun setSleepMode(enabled: Boolean, minimumIntervalUs: Int = 0, boost: Boolean = false): Int {
        native.requireOpen()
        check(enabled || !interpolationEnabled) { "Disable XeSS-FG before turning off XeLL" }
        require(minimumIntervalUs >= 0) { "The minimum frame interval is in non-negative microseconds" }
        require(!boost) { "XeLL boost is unsupported by this SDK" }
        return Arena.ofConfined().use { scope ->
            val params = scope.allocate(XellSleepParams.layout)
            val p = NPointer<XellSleepParams>(params.address())
            p.minimumIntervalUs = minimumIntervalUs.toUInt()
            p.modeBits = if (enabled) 1u else 0u
            raw.xellSetSleepMode(native.handle, params).checkXell(XellFunction.xellSetSleepMode)
        }
    }

    /** Returns the configured policy. This query cannot establish a latency improvement. */
    public fun sleepMode(): XellSleepMode = Arena.ofConfined().use { scope ->
        native.requireOpen()
        val params = scope.allocate(XellSleepParams.layout)
        raw.xellGetSleepMode(native.handle, params).checkXell(XellFunction.xellGetSleepMode)
        val p = NPointer<XellSleepParams>(params.address())
        XellSleepMode(p.modeBits and 1u != 0u, p.minimumIntervalUs.toInt(), p.modeBits and 2u != 0u)
    }

    /** Start a fresh uint32_t frame ID before input sampling. The counter may wrap. */
    public fun sleep(id: Int): Int {
        native.requireOpen()
        if (started) {
            checkFrameComplete()
            require(id - currentId > 0) { "Duplicate or stale XeLL frame ID ${id.toUInt()}" }
        }
        val result = raw.xellSleep(native.handle, id).checkXell(XellFunction.xellSleep)
        started = true
        currentId = id
        markers = 0
        return result
    }

    /** Start/end pairs may overlap. Simulation start must be first, and INPUT_SAMPLE is optional. */
    public fun marker(id: Int, marker: XellMarker): Int {
        native.requireOpen()
        check(started && id == currentId) { "Call XeLL sleep for frame ${id.toUInt()} before submitting markers" }
        require(marker != XellMarker.MARKER_COUNT) { "MARKER_COUNT is a sentinel" }
        val bit = 1 shl marker.value
        check(markers and bit == 0) { "Duplicate XeLL $marker for frame ${id.toUInt()}" }
        check(markers != 0 || marker == XellMarker.SIMULATION_START) { "SIMULATION_START must be the first XeLL marker" }
        if (marker == XellMarker.SIMULATION_END || marker == XellMarker.RENDERSUBMIT_END || marker == XellMarker.PRESENT_END) {
            check(markers and (bit shr 1) != 0) { "Missing start for XeLL $marker" }
        }
        val result = raw.xellAddMarkerData(native.handle, id, marker.value).checkXell(XellFunction.xellAddMarkerData)
        markers = markers or bit
        return result
    }

    public fun checkFrameComplete() {
        native.requireOpen()
        val required = (1 shl XellMarker.INPUT_SAMPLE.value) - 1
        check(started && markers and required == required) { "Incomplete XeLL markers for frame ${currentId.toUInt()}" }
    }

    internal fun requireFrame(id: Int, presenting: Boolean = false) {
        native.requireOpen()
        check(started && id == currentId) { "XeSS-FG present ID must match the current XeLL frame" }
        if (presenting) {
            check(markers and (1 shl XellMarker.PRESENT_START.value) != 0 &&
                markers and (1 shl XellMarker.PRESENT_END.value) == 0) {
                "Set the XeSS-FG present ID between XeLL PRESENT_START and PRESENT_END"
            }
        }
    }

    /** Copies the complete 64-entry SDK history. Timestamps are in nanoseconds. */
    public fun frameReports(): List<XellFrameReport> = Arena.ofConfined().use { scope ->
        native.requireOpen()
        val reports = scope.allocate(XellFrameReportInfo.layout, 64)
        raw.xellGetFramesReports(native.handle, reports).checkXell(XellFunction.xellGetFramesReports)
        val base = NPointer<XellFrameReportInfo>(reports.address())
        List(64) { index ->
            val p = base[index.toLong()]
            XellFrameReport(
                p.m_frame_id.toInt(), p.m_sim_start_ts, p.m_sim_end_ts, p.m_render_submit_start_ts,
                p.m_render_submit_end_ts, p.m_present_start_ts, p.m_present_end_ts,
            )
        }
    }

    override fun close(): Unit = native.close {
        check(!connected) { "Destroy the connected XeSS-FG context before XeLL" }
        raw.xellDestroyContext(native.handle).checkXell(XellFunction.xellDestroyContext)
    }
}
