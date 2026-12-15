package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT

/** SDK-owned token, valid until finish or the next beginFrame. Never fabricated from a number. */
public class SlFrame internal constructor(
    internal val owner: StreamlineRuntime,
    public val frameId: Int,
    internal val token: MemorySegment,
) {
    private val sequence = SlFrameSequence(owner.reflexConfigured, owner.pclConfigured)
    private val raw get() = owner.raw
    private val session get() = owner.session

    internal fun checkCurrent() {
        owner.checkCurrent(this)
        check(!sequence.finished) { "Streamline frame $frameId is already finished" }
    }

    /** Execute once before simulation, including when Reflex mode is OFF. */
    public fun sleep(): Int {
        checkCurrent()
        sequence.beforeSleep()
        val status = raw.result("slReflexSleep", raw.sleep(session, token))
        if (status == 0) sequence.slept = true
        return status
    }

    public fun marker(marker: SlMarker): Int {
        checkCurrent()
        sequence.beforeMarker(marker)
        val status = raw.result("slPCLSetMarker", raw.marker(session, token, marker.value))
        if (status == 0) sequence.accept(marker)
        return status
    }

    public fun setCamera(current: SlCamera, previous: SlCamera, viewport: Int = 0): Int {
        checkCurrent()
        require(viewport >= 0)
        return Arena.ofConfined().use { scope ->
            val data = scope.allocate(CslCamera.layout)
            val c = NPointer<CslCamera>(data.address())
            data.writeFloats(c.worldToView._address, current.worldToView)
            data.writeFloats(c.viewToClip._address, current.viewToClip)
            data.writeFloats(c.prevWorldToView._address, previous.worldToView)
            data.writeFloats(c.prevViewToClip._address, previous.viewToClip)
            raw.result("slReflexSetCameraData", raw.camera(session, token, viewport, data))
        }
    }

    public fun predictedCamera(viewport: Int = 0): SlCamera {
        checkCurrent()
        require(viewport >= 0)
        return Arena.ofConfined().use { scope ->
            val data = scope.allocate(CslCamera.layout)
            raw.checked("slReflexGetPredictedCameraData", raw.predictedCamera(session, token, viewport, data))
            val c = NPointer<CslCamera>(data.address())
            fun read(address: Long) = data.asSlice(address - data.address(), 64).toArray(JAVA_FLOAT)
            SlCamera(read(c.worldToView._address), read(c.viewToClip._address))
        }
    }

    /** Validate the six primary PCL markers on a rendered frame. Repeat calls are harmless. */
    public fun finish() {
        owner.checkCurrent(this)
        sequence.finish()
    }
}

internal fun MemorySegment.writeFloats(address: Long, values: FloatArray) {
    require(values.all { it.isFinite() }) { "Non-finite Streamline camera data" }
    MemorySegment.copy(values, 0, this, JAVA_FLOAT, address - address(), values.size)
}

internal class SlFrameSequence(private val needsSleep: Boolean, private val needsMarkers: Boolean) {
    private var next = 0
    var slept = false
    var finished = false
        private set

    fun beforeSleep() {
        check(!finished && !slept && next == 0) { "Reflex sleep must run once before simulation" }
    }

    fun beforeMarker(marker: SlMarker) {
        check(!needsSleep || slept || marker.value > 5) { "Missing Reflex sleep before simulation" }
        check(!finished && (marker.value > 5 || marker.value == next)) {
            "Out-of-order PCL marker $marker, expected index $next"
        }
    }

    fun accept(marker: SlMarker) {
        if (marker.value <= 5) ++next
    }

    fun finish() {
        check(!needsSleep || slept) { "Missing Reflex sleep" }
        check((!needsMarkers && next == 0) || next == 6) { "Incomplete PCL sequence, missing marker index $next" }
        finished = true
    }
}
