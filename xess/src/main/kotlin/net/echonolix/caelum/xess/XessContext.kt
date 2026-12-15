package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT

/** Managed XeSS-SR context. Finish all GPU work before reinitializing or closing. */
public sealed class XessContext protected constructor(
    internal val runtime: XessRuntime,
    internal val handle: MemorySegment,
    private val storage: Arena,
    public val backend: XessBackend,
) : AutoCloseable {
    internal val raw: XessRaw get() = runtime.raw
    private var logger: XessLogger? = null
    private var closed = false
    private enum class InitState { NEW, READY, FAILED }
    private var initState = InitState.NEW
    private var builtFlags: Int? = null
    private var builtCache = 0L
    internal var outputWidth = 0
        private set
    internal var outputHeight = 0
        private set
    internal var initFlags = 0
        private set

    internal fun requireContext() {
        runtime.requireOpen()
        check(!closed) { "XeSS context is closed" }
        logger?.checkFailure()
    }

    private fun Int.checkContext(function: XessFunction): Int = checkXess(function, backend)

    internal fun requireInitialized() {
        requireContext()
        check(initState == InitState.READY) { "Initialize the XeSS context before using it" }
    }

    /** A zero version is normal on a non-Intel GPU. */
    public fun intelXeFXVersion(): XessVersion {
        requireContext()
        return readVersion { raw.xessGetIntelXeFXVersion(handle, it).checkContext(XessFunction.xessGetIntelXeFXVersion) }
    }

    /** False means the explicit old-driver warning. Unsupported devices and drivers throw [XessException]. */
    public fun isOptimalDriver(): Boolean {
        requireContext()
        val result = raw.xessIsOptimalDriver(handle)
        if (result == XessResult.WARNING_OLD_DRIVER.value) return false
        result.checkContext(XessFunction.xessIsOptimalDriver)
        return true
    }

    public fun properties(width: Int, height: Int): XessProperties = Arena.ofConfined().use { scope ->
        requireContext()
        val output = scope.outputSize(width, height)
        val props = scope.allocate(XessPropertiesInfo.layout)
        raw.xessGetProperties(handle, output, props).checkContext(XessFunction.xessGetProperties)
        val fields = NPointer<XessPropertiesInfo>(props.address())
        XessProperties(fields.requiredDescriptorCount, fields.tempBufferHeapSize, fields.tempTextureHeapSize)
    }

    /** Compatibility query for a single size. Prefer [optimalInputResolution] to obtain the dynamic range. */
    public fun inputResolution(width: Int, height: Int, quality: XessQuality): XessResolution =
        Arena.ofConfined().use { scope ->
            requireContext()
            val output = scope.outputSize(width, height)
            val input = scope.allocate(Xess2D.layout)
            raw.xessGetInputResolution(handle, output, quality.value, input).checkContext(XessFunction.xessGetInputResolution)
            input.resolution()
        }

    public fun optimalInputResolution(width: Int, height: Int, quality: XessQuality): XessResolutionRange =
        Arena.ofConfined().use { scope ->
            requireContext()
            val output = scope.outputSize(width, height)
            val optimal = scope.allocate(Xess2D.layout)
            val minimum = scope.allocate(Xess2D.layout)
            val maximum = scope.allocate(Xess2D.layout)
            raw.xessGetOptimalInputResolution(handle, output, quality.value, optimal, minimum, maximum)
                .checkContext(XessFunction.xessGetOptimalInputResolution)
            XessResolutionRange(optimal.resolution(), minimum.resolution(), maximum.resolution())
        }

    /** Compatibility mode. Re-query input sizes and initialize again to apply a change. */
    public fun forceLegacyScaleFactors(force: Boolean) {
        requireContext()
        raw.xessForceLegacyScaleFactors(handle, force).checkContext(XessFunction.xessForceLegacyScaleFactors)
    }

    public fun setJitterScale(x: Float, y: Float) {
        requireContext()
        raw.xessSetJitterScale(handle, x, y).checkContext(XessFunction.xessSetJitterScale)
    }

    public fun jitterScale(): XessScale = getScale(XessFunction.xessGetJitterScale, raw::xessGetJitterScale)

    public fun setVelocityScale(x: Float, y: Float) {
        requireContext()
        raw.xessSetVelocityScale(handle, x, y).checkContext(XessFunction.xessSetVelocityScale)
    }

    public fun velocityScale(): XessScale = getScale(XessFunction.xessGetVelocityScale, raw::xessGetVelocityScale)

    private inline fun getScale(
        function: XessFunction, query: (MemorySegment, MemorySegment, MemorySegment) -> Int,
    ): XessScale = Arena.ofConfined().use { scope ->
        requireContext()
        val x = scope.allocate(JAVA_FLOAT)
        val y = scope.allocate(JAVA_FLOAT)
        query(handle, x, y).checkContext(function)
        XessScale(x.get(JAVA_FLOAT, 0), y.get(JAVA_FLOAT, 0))
    }

    public fun setExposureMultiplier(scale: Float) {
        requireContext()
        raw.xessSetExposureMultiplier(handle, scale).checkContext(XessFunction.xessSetExposureMultiplier)
    }

    public fun exposureMultiplier(): Float = Arena.ofConfined().use { scope ->
        requireContext()
        val value = scope.allocate(JAVA_FLOAT)
        raw.xessGetExposureMultiplier(handle, value).checkContext(XessFunction.xessGetExposureMultiplier)
        value.get(JAVA_FLOAT, 0)
    }

    public fun setMaxResponsiveMaskValue(value: Float) {
        requireContext()
        require(value in 0f..1f) { "Responsive mask maximum must be in [0, 1]" }
        raw.xessSetMaxResponsiveMaskValue(handle, value).checkContext(XessFunction.xessSetMaxResponsiveMaskValue)
    }

    public fun maxResponsiveMaskValue(): Float = Arena.ofConfined().use { scope ->
        requireContext()
        val value = scope.allocate(JAVA_FLOAT)
        raw.xessGetMaxResponsiveMaskValue(handle, value).checkContext(XessFunction.xessGetMaxResponsiveMaskValue)
        value.get(JAVA_FLOAT, 0)
    }

    /**
     * Receives a copied UTF-8 message on an SDK thread. The listener must never re-enter XeSS.
     * A thrown listener exception is reported by the next managed context operation or close.
     * A null listener stops delivery. The stub remains valid until context destruction.
     */
    public fun setLoggingCallback(level: XessLogLevel, listener: ((XessLogLevel, String) -> Unit)?) {
        requireContext()
        if (listener == null) {
            logger?.listener = null
            return
        }
        val target = logger ?: XessLogger().also { logger = it }
        val previous = target.listener
        target.listener = listener
        try {
            raw.xessSetLoggingCallback(handle, level.value, target.stub).checkContext(XessFunction.xessSetLoggingCallback)
        } catch (failure: Throwable) {
            target.listener = previous
            throw failure
        }
    }

    internal fun startBuild(flags: Int, cache: Long, build: () -> Unit) {
        requireContext()
        check(initState == InitState.NEW && builtFlags == null) {
            "Build pipelines only once between context creation and initialization"
        }
        build()
        builtFlags = flags
        builtCache = cache
    }

    /** False means a successful asynchronous build is still running. */
    public fun pipelinesReady(): Boolean {
        requireContext()
        check(initState == InitState.NEW && builtFlags != null) { "Query build status after buildPipelines and before initialize" }
        val result = raw.xessGetPipelineBuildStatus(handle)
        if (result == XessResult.ERROR_OPERATION_IN_PROGRESS.value) return false
        result.checkContext(XessFunction.xessGetPipelineBuildStatus)
        return true
    }

    internal fun initializeWith(width: Int, height: Int, flags: Int, cache: Long, init: () -> Unit) {
        requireContext()
        if (builtFlags != null) {
            require(builtFlags == flags && builtCache == cache) {
                "XeSS pipeline build and initialization must use the same flags and cache or library"
            }
        }
        // A failed init or reinit no longer permits execution or a late BuildPipelines call.
        initState = InitState.FAILED
        init()
        outputWidth = width
        outputHeight = height
        initFlags = flags
        builtFlags = null
        initState = InitState.READY
    }

    internal fun enabled(flag: XessInitFlag): Boolean = initFlags and flag.value != 0

    internal fun validateFrame(
        inputWidth: Int, inputHeight: Int, jitterX: Float, jitterY: Float,
        hasDepth: Boolean, hasExposure: Boolean, hasMask: Boolean,
    ) {
        requireInitialized()
        require(inputWidth > 0 && inputHeight > 0) { "Invalid XeSS input size ${inputWidth}x$inputHeight" }
        require(jitterX in -0.5f..0.5f && jitterY in -0.5f..0.5f) { "XeSS jitter must be in [-0.5, 0.5]" }
        require(hasDepth || enabled(XessInitFlag.HIGH_RES_MV)) { "Low-resolution motion requires depth" }
        require(hasExposure == enabled(XessInitFlag.EXPOSURE_SCALE_TEXTURE)) { "Exposure texture does not match init flags" }
        require(hasMask == enabled(XessInitFlag.RESPONSIVE_PIXEL_MASK)) { "Responsive mask does not match init flags" }
    }

    final override fun close() {
        runtime.requireOwner()
        if (closed) return
        logger?.requireOutsideCallback()
        raw.xessDestroyContext(handle).checkContext(XessFunction.xessDestroyContext)
        closed = true
        runtime.released()
        storage.close()
        logger?.close()
    }
}
