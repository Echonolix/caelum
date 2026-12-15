package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.fsr.enums.FfxApiConfigureUpscaleKey
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT

/** Native context tied to one runtime, one device and the rendering thread that created it. */
public abstract class FsrContext internal constructor(
    internal val state: FsrState,
    public val providerVersion: FsrVersion,
) : AutoCloseable {
    private val runtime = state.backend.runtime
    private val queries = FsrQueries(state.backend, state.cell, providerVersion)
    private val scope = state.arena.asAllocateScope()
    private val empty = FfxApiResource.allocate(scope).ptr()
    private val dispatch = FfxDispatchDescUpscale.allocate(scope).ptr()
    private val mask = FfxDispatchDescUpscaleGenerateReactiveMask.allocate(scope).ptr()
    private val jitterX = state.arena.allocate(JAVA_FLOAT)
    private val jitterY = state.arena.allocate(JAVA_FLOAT)
    private val jitter = FfxQueryDescUpscaleGetJitterOffset.allocate(scope) {
        pOutX = NPointer(jitterX.address())
        pOutY = NPointer(jitterY.address())
    }
    private var requirements: FsrResourceRequirements? = null

    internal fun requireOpen() {
        runtime.requireOpen()
        check(state.live) { "FSR context is closed" }
        state.callbacks.checkFailure()
    }

    public fun renderSize(display: FsrExtent, quality: FsrQuality = FsrQuality.QUALITY): FsrExtent {
        requireOpen()
        return queries.renderSize(display, quality)
    }

    public fun upscaleRatio(quality: FsrQuality): Float {
        requireOpen()
        return queries.ratio(quality)
    }

    public fun jitterPhaseCount(renderWidth: Int, displayWidth: Int): Int {
        requireOpen()
        return queries.phaseCount(renderWidth, displayWidth)
    }

    public fun jitterOffset(index: Int, phaseCount: Int): FsrJitter {
        requireOpen()
        require(index >= 0 && phaseCount > 0)
        jitter.index = index
        jitter.phaseCount = phaseCount
        jitterX.set(JAVA_FLOAT, 0, 0f)
        jitterY.set(JAVA_FLOAT, 0, 0f)
        val result = state.backend.withDevice { runtime.raw.ffxQuery(state.cell, jitter.header.segment) }
        runtime.checkResult("ffxQuery(jitter offset)", result, providerVersion)
        return FsrJitter(jitterX.get(JAVA_FLOAT, 0), jitterY.get(JAVA_FLOAT, 0))
    }

    public fun resourceRequirements(): FsrResourceRequirements {
        requireOpen()
        return queries.requirements().also { requirements = it }
    }

    public fun gpuMemoryUsage(): FsrMemoryUsage {
        requireOpen()
        return queries.memory()
    }

    public fun configure(key: FfxApiConfigureUpscaleKey, value: Float) {
        require(value.isFinite())
        Arena.ofConfined().use { arena ->
            configure(key.value.toULong(), 0uL, arena.allocateFrom(JAVA_FLOAT, value))
        }
    }

    /** For raw keys, retain any storage referenced through [ptr] for the period required by the key. */
    public fun configure(key: ULong, u64: ULong, ptr: MemorySegment = MemorySegment.NULL) {
        requireOpen()
        Arena.ofConfined().use { arena ->
            val desc = FfxConfigureDescUpscaleKeyValue.allocate(arena.asAllocateScope()) {
                this.key = key
                this.u64 = u64
                this.ptr = ptr.pointer()
            }
            val result = state.backend.withDevice { runtime.raw.ffxConfigure(state.cell, desc.header.segment) }
            runtime.checkResult("ffxConfigure(upscale key $key)", result, providerVersion)
            state.callbacks.checkFailure()
            requirements = null
        }
    }

    internal fun record(command: MemorySegment, frame: FsrFrame) {
        requireOpen()
        require(frame.renderSize.fitsIn(state.maxRenderSize) && frame.upscaleSize.fitsIn(state.maxUpscaleSize))
        val needs = requirements ?: resourceRequirements()
        require(!needs.requiresExposure || frame.exposure != null || state.flags and 32u != 0u) { "FSR requires exposure" }
        require(!needs.requiresReactive || frame.reactive != null) { "FSR requires a reactive mask" }
        require(!needs.requiresTransparencyAndComposition || frame.transparencyAndComposition != null) {
            "FSR requires a transparency and composition mask"
        }
        val motionSize = if (state.flags and 2u == 0u) frame.renderSize else frame.upscaleSize
        dispatch.commandList = command.pointer()
        frame.color.write(this, dispatch.color, frame.renderSize)
        frame.depth.write(this, dispatch.depth, frame.renderSize)
        frame.motionVectors.write(this, dispatch.motionVectors, motionSize)
        frame.output.write(this, dispatch.output, frame.upscaleSize, output = true)
        if (frame.exposure == null) dispatch.exposure = empty else frame.exposure.write(this, dispatch.exposure, ONE_PIXEL)
        if (frame.reactive == null) dispatch.reactive = empty else frame.reactive.write(this, dispatch.reactive, frame.renderSize)
        if (frame.transparencyAndComposition == null) dispatch.transparencyAndComposition = empty
        else frame.transparencyAndComposition.write(this, dispatch.transparencyAndComposition, frame.renderSize)
        dispatch.jitterOffset.x = frame.jitter.x
        dispatch.jitterOffset.y = frame.jitter.y
        dispatch.motionVectorScale.x = frame.motionVectorScaleX
        dispatch.motionVectorScale.y = frame.motionVectorScaleY
        dispatch.renderSize.write(frame.renderSize)
        dispatch.upscaleSize.write(frame.upscaleSize)
        dispatch.enableSharpening = if (frame.enableSharpening) 1u else 0u
        dispatch.sharpness = frame.sharpness
        dispatch.frameTimeDelta = frame.frameTimeDelta
        dispatch.preExposure = frame.preExposure
        dispatch.reset = if (frame.reset) 1u else 0u
        dispatch.cameraNear = frame.cameraNear
        dispatch.cameraFar = frame.cameraFar
        dispatch.cameraFovAngleVertical = frame.cameraFovAngleVertical
        dispatch.viewSpaceToMetersFactor = frame.viewSpaceToMetersFactor
        dispatch.flags = frame.flags
        submit(dispatch.header)
    }

    internal fun recordMask(command: MemorySegment, frame: FsrReactiveMask) {
        requireOpen()
        require(frame.renderSize.fitsIn(state.maxRenderSize))
        mask.commandList = command.pointer()
        frame.colorOpaqueOnly.write(this, mask.colorOpaqueOnly, frame.renderSize)
        frame.colorPreUpscale.write(this, mask.colorPreUpscale, frame.renderSize)
        frame.outReactive.write(this, mask.outReactive, frame.renderSize, output = true)
        mask.renderSize.write(frame.renderSize)
        mask.scale = frame.scale
        mask.cutoffThreshold = frame.cutoffThreshold
        mask.binaryValue = frame.binaryValue
        mask.flags = frame.flags
        submit(mask.header)
    }

    private fun submit(header: NPointer<FfxApiHeader>) {
        val status = state.backend.withDevice { runtime.raw.ffxDispatch(state.cell, header.segment) }
        runtime.checkResult("ffxDispatch(0x${header.type.toString(16)})", status, providerVersion)
        state.callbacks.checkFailure()
    }

    /** The application must drain submitted GPU work before calling this method. */
    override fun close(): Unit = state.close()

    private companion object {
        val ONE_PIXEL = FsrExtent(1, 1)
    }
}
