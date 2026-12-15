package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.dlss.consts.CSL_ABI_VERSION
import net.echonolix.caelum.dlss.consts.CSL_SDK_VERSION
import net.echonolix.caelum.dlss.handles.StreamlineSessionHandle
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/** Exact C ABI, scoped to the bridge lookup. Never mix owners or manually close a managed session. */
public class StreamlineRaw(public val lookup: SymbolLookup) {
    private val linker = Linker.nativeLinker()
    internal val descriptors = linkedMapOf<String, FunctionDescriptor>()

    private fun bind(name: String, result: MemoryLayout, vararg args: MemoryLayout): MethodHandle {
        val address = lookup.find(name).orElseThrow { UnsatisfiedLinkError("Missing Streamline bridge export $name") }
        val type = FunctionDescriptor.of(result, *args)
        descriptors[name] = type
        return linker.downcallHandle(address, type)
    }

    private fun version(name: String, expected: Int): Int {
        val value = bind(name, JAVA_INT).invokeExact() as Int
        if (value != expected) throw UnsatisfiedLinkError("$name returned $value, expected $expected")
        return value
    }

    public val abiVersion: Int = version("csl_abi_version", CSL_ABI_VERSION)
    public val sdkVersion: Int = version("csl_sdk_version", CSL_SDK_VERSION)

    private val errorHandle = bind("csl_last_error", ADDRESS)
    private val openHandle = bind("csl_open", JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    private val shutdownHandle = bind("csl_shutdown", JAVA_INT, ADDRESS)
    private val closeHandle = bind("csl_close", JAVA_INT, ADDRESS)
    private val requirementsHandle = bind("csl_requirements", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val featureVersionHandle = bind("csl_feature_version", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val supportHandle = bind("csl_support", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val loadedHandle = bind("csl_loaded", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val setDeviceHandle = bind("csl_set_device", JAVA_INT, ADDRESS, ADDRESS)
    private val upgradeHandle = bind("csl_upgrade", JAVA_INT, ADDRESS, ADDRESS)
    private val nativeHandle = bind("csl_native", JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    private val reflexOptionsHandle = bind("csl_reflex_options", JAVA_INT, ADDRESS, ADDRESS)
    private val reflexStateHandle = bind("csl_reflex_state", JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT)
    private val pclOptionsHandle = bind("csl_pcl_options", JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)
    private val pclStateHandle = bind("csl_pcl_state", JAVA_INT, ADDRESS, ADDRESS)
    private val beginHandle = bind("csl_begin", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val sleepHandle = bind("csl_sleep", JAVA_INT, ADDRESS, ADDRESS)
    private val markerHandle = bind("csl_marker", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT)
    private val cameraHandle = bind("csl_camera", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val predictedCameraHandle = bind("csl_predicted_camera", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)

    private val dlssGOptionsHandle = bind("csl_dlss_g_options", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val dlssGStateHandle = bind("csl_dlss_g_state", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    private val dlssOptionsHandle = bind("csl_dlss_options", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val dlssOptimalHandle = bind("csl_dlss_optimal", JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    private val dlssStateHandle = bind("csl_dlss_state", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
    private val constantsHandle = bind("csl_constants", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val tagHandle = bind("csl_tag", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT)
    private val evaluateDlssHandle = bind("csl_evaluate_dlss", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val freeResourcesHandle = bind("csl_free_resources", JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT)

    public fun lastError(): String = (errorHandle.invokeExact() as MemorySegment).reinterpret(1024).getString(0)

    internal fun result(operation: String, code: Int): Int {
        if (code < 0) throw StreamlineException(operation, code, lastError())
        return code
    }

    internal fun checked(operation: String, code: Int) {
        if (code != 0) throw StreamlineException(operation, code, lastError())
    }

    public fun open(config: MemorySegment, session: MemorySegment, dispatch: MemorySegment): Int =
        openHandle.invokeExact(config, session, dispatch) as Int

    public fun shutdown(session: StreamlineSessionHandle): Int =
        shutdownHandle.invokeExact(session.address) as Int

    public fun close(session: StreamlineSessionHandle): Int =
        closeHandle.invokeExact(session.address) as Int

    public fun requirements(session: StreamlineSessionHandle, feature: Int, out: MemorySegment): Int =
        requirementsHandle.invokeExact(session.address, feature, out) as Int

    public fun featureVersion(session: StreamlineSessionHandle, feature: Int, out: MemorySegment): Int =
        featureVersionHandle.invokeExact(session.address, feature, out) as Int

    public fun support(session: StreamlineSessionHandle, feature: Int, adapter: MemorySegment): Int =
        supportHandle.invokeExact(session.address, feature, adapter) as Int

    public fun loaded(session: StreamlineSessionHandle, feature: Int, out: MemorySegment): Int =
        loadedHandle.invokeExact(session.address, feature, out) as Int

    public fun setDevice(session: StreamlineSessionHandle, device: MemorySegment): Int =
        setDeviceHandle.invokeExact(session.address, device) as Int

    public fun upgrade(session: StreamlineSessionHandle, ownedCell: MemorySegment): Int =
        upgradeHandle.invokeExact(session.address, ownedCell) as Int

    public fun native(session: StreamlineSessionHandle, proxy: MemorySegment, underlying: MemorySegment): Int =
        nativeHandle.invokeExact(session.address, proxy, underlying) as Int

    public fun reflexOptions(session: StreamlineSessionHandle, options: MemorySegment): Int =
        reflexOptionsHandle.invokeExact(session.address, options) as Int

    public fun reflexState(session: StreamlineSessionHandle, out: MemorySegment, reports: MemorySegment, capacity: Int): Int =
        reflexStateHandle.invokeExact(session.address, out, reports, capacity) as Int

    public fun pclOptions(session: StreamlineSessionHandle, key: Int, idThread: Int): Int =
        pclOptionsHandle.invokeExact(session.address, key, idThread) as Int

    public fun pclState(session: StreamlineSessionHandle, out: MemorySegment): Int =
        pclStateHandle.invokeExact(session.address, out) as Int

    public fun begin(session: StreamlineSessionHandle, frameId: Int, frame: MemorySegment): Int =
        beginHandle.invokeExact(session.address, frameId, frame) as Int

    public fun sleep(session: StreamlineSessionHandle, frame: MemorySegment): Int =
        sleepHandle.invokeExact(session.address, frame) as Int

    public fun marker(session: StreamlineSessionHandle, frame: MemorySegment, marker: Int): Int =
        markerHandle.invokeExact(session.address, frame, marker) as Int

    public fun camera(session: StreamlineSessionHandle, frame: MemorySegment, viewport: Int, data: MemorySegment): Int =
        cameraHandle.invokeExact(session.address, frame, viewport, data) as Int

    public fun predictedCamera(session: StreamlineSessionHandle, frame: MemorySegment, viewport: Int, data: MemorySegment): Int =
        predictedCameraHandle.invokeExact(session.address, frame, viewport, data) as Int

    public fun dlssGOptions(session: StreamlineSessionHandle, viewport: Int, options: MemorySegment): Int =
        dlssGOptionsHandle.invokeExact(session.address, viewport, options) as Int

    public fun dlssGState(session: StreamlineSessionHandle, viewport: Int, options: MemorySegment, out: MemorySegment): Int =
        dlssGStateHandle.invokeExact(session.address, viewport, options, out) as Int

    public fun dlssOptions(session: StreamlineSessionHandle, viewport: Int, options: MemorySegment): Int =
        dlssOptionsHandle.invokeExact(session.address, viewport, options) as Int

    public fun dlssOptimal(session: StreamlineSessionHandle, options: MemorySegment, out: MemorySegment): Int =
        dlssOptimalHandle.invokeExact(session.address, options, out) as Int

    public fun dlssState(session: StreamlineSessionHandle, viewport: Int, out: MemorySegment): Int =
        dlssStateHandle.invokeExact(session.address, viewport, out) as Int

    public fun constants(session: StreamlineSessionHandle, frame: MemorySegment, viewport: Int, data: MemorySegment): Int =
        constantsHandle.invokeExact(session.address, frame, viewport, data) as Int

    public fun tag(session: StreamlineSessionHandle, frame: MemorySegment, viewport: Int, command: MemorySegment, tags: MemorySegment, count: Int): Int =
        tagHandle.invokeExact(session.address, frame, viewport, command, tags, count) as Int

    public fun evaluateDlss(session: StreamlineSessionHandle, frame: MemorySegment, viewport: Int, command: MemorySegment): Int =
        evaluateDlssHandle.invokeExact(session.address, frame, viewport, command) as Int

    public fun freeResources(session: StreamlineSessionHandle, viewport: Int, feature: Int): Int =
        freeResourcesHandle.invokeExact(session.address, viewport, feature) as Int
}
