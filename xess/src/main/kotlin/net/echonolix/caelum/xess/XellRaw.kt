package net.echonolix.caelum.xess

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT

public typealias XellResult = net.echonolix.caelum.xess.enums.XellResult
public typealias XellMarker = net.echonolix.caelum.xess.enums.XellMarker
public typealias XellLogLevel = XessLogLevel

public enum class XellFunction(vararg args: MemoryLayout) {
    xellDestroyContext(ADDRESS),
    xellSetSleepMode(ADDRESS, ADDRESS),
    xellGetSleepMode(ADDRESS, ADDRESS),
    xellSleep(ADDRESS, JAVA_INT),
    xellAddMarkerData(ADDRESS, JAVA_INT, JAVA_INT),
    xellGetVersion(ADDRESS),
    xellSetLoggingCallback(ADDRESS, JAVA_INT, ADDRESS),
    xellGetFramesReports(ADDRESS, ADDRESS),
    xellD3D12CreateContext(ADDRESS, ADDRESS);

    public val descriptor: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, *args)
}

public class XellException(public val function: XellFunction, public val code: Int) : IllegalStateException(
    "${function.name} returned ${XellResult.entries.firstOrNull { it.value == code }?.name ?: "unknown XeLL status"} ($code)",
)

internal fun Int.checkXell(function: XellFunction): Int {
    if (this != 0) throw XellException(function, this)
    return this
}

/** Direct XeLL calls. Frame IDs retain their uint32_t bit pattern. The caller owns all raw lifetimes. */
public class XellRaw internal constructor(private val library: IntelOptionalLibrary) {
    public fun xellDestroyContext(context: MemorySegment): Int =
        library[XellFunction.xellDestroyContext].invokeExact(context) as Int

    public fun xellSetSleepMode(context: MemorySegment, params: MemorySegment): Int =
        library[XellFunction.xellSetSleepMode].invokeExact(context, params) as Int

    public fun xellGetSleepMode(context: MemorySegment, params: MemorySegment): Int =
        library[XellFunction.xellGetSleepMode].invokeExact(context, params) as Int

    public fun xellSleep(context: MemorySegment, frameId: Int): Int =
        library[XellFunction.xellSleep].invokeExact(context, frameId) as Int

    public fun xellAddMarkerData(context: MemorySegment, frameId: Int, marker: Int): Int =
        library[XellFunction.xellAddMarkerData].invokeExact(context, frameId, marker) as Int

    public fun xellGetVersion(version: MemorySegment): Int =
        library[XellFunction.xellGetVersion].invokeExact(version) as Int

    public fun xellSetLoggingCallback(context: MemorySegment, level: Int, callback: MemorySegment): Int =
        library[XellFunction.xellSetLoggingCallback].invokeExact(context, level, callback) as Int

    /** The SDK always writes space for 64 xell_frame_report_t elements. */
    public fun xellGetFramesReports(context: MemorySegment, reports: MemorySegment): Int =
        library[XellFunction.xellGetFramesReports].invokeExact(context, reports) as Int

    public fun xellD3D12CreateContext(device: MemorySegment, out: MemorySegment): Int =
        library[XellFunction.xellD3D12CreateContext].invokeExact(device, out) as Int

    public companion object {
        public val LOG_CALLBACK_DESCRIPTOR: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT)
    }
}
