package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dlss.Cleanup
import net.echonolix.caelum.dlss.NgxOwners
import net.echonolix.caelum.dlss.structs.*
import org.junit.jupiter.api.io.TempDir
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import kotlin.test.*

class StreamlineTest {
    @Test
    fun rawAllocationsPreserveSdkDefaultsAndClearPointers() {
        Arena.ofConfined().use { scope ->
            val alloc = scope.asAllocateScope()
            assertEquals(1u, CslDlssGOptions.allocate(alloc).numFramesToGenerate)
            assertEquals(UInt.MAX_VALUE, CslTag.allocate(alloc).state)
            assertEquals(0L, CslFrame.allocate(alloc).token._address)
            assertEquals(0u, CslReflexOptions.allocate(alloc).mode)
            assertEquals(Float.MAX_VALUE, CslConstants.allocate(alloc).motionVectorsInvalidValue)
            val options = CslDlssOptions.allocate(alloc) { outputWidth = 3840u }
            assertEquals(3840u, options.outputWidth)
            assertEquals(UInt.MAX_VALUE, options.outputHeight)
            assertEquals(1f, options.preExposure)
            assertEquals(1u, options.hdr)
        }
    }

    @Test
    fun distinctOwnersAndFailureUnwind() {
        val direct = Cleanup()
        val second = Cleanup()
        val interposer = Cleanup()
        try {
            NgxOwners.reserve(direct, false)
            NgxOwners.reserve(second, false)
            assertFailsWith<IllegalStateException> { NgxOwners.reserve(interposer, true) }
            direct.release()
            assertFailsWith<IllegalStateException> { NgxOwners.reserve(interposer, true) }
            second.release()
            NgxOwners.reserve(interposer, true)
            assertFailsWith<IllegalStateException> { NgxOwners.reserve(direct, false) }
            assertFailsWith<IllegalStateException> { NgxOwners.reserve(second, true) }
        } finally {
            direct.release()
            second.release()
            interposer.release()
        }
    }

    @Test
    fun markersDetectGapsDuplicatesSleepOrderAndStaleFrames() {
        SlFrameSequence(needsSleep = false, needsMarkers = false).finish()
        val sequence = SlFrameSequence(needsSleep = true, needsMarkers = true)
        assertFailsWith<IllegalStateException> { sequence.beforeMarker(SlMarker.SIMULATION_START) }
        assertFailsWith<IllegalStateException> { sequence.finish() }
        sequence.beforeSleep()
        sequence.slept = true
        assertFailsWith<IllegalStateException> { sequence.finish() }
        assertFailsWith<IllegalStateException> { sequence.beforeSleep() }
        assertFailsWith<IllegalStateException> { sequence.beforeMarker(SlMarker.PRESENT_END) }
        for (marker in SlMarker.entries.take(6)) {
            sequence.beforeMarker(marker)
            sequence.accept(marker)
            assertFailsWith<IllegalStateException> { sequence.beforeMarker(marker) }
            if (marker == SlMarker.SIMULATION_START) {
                assertFailsWith<IllegalStateException> { sequence.finish() }
                sequence.beforeMarker(SlMarker.CONTROLLER_INPUT_SAMPLE)
                sequence.accept(SlMarker.CONTROLLER_INPUT_SAMPLE)
            }
        }
        sequence.finish()
        sequence.finish()
        assertFailsWith<IllegalStateException> { sequence.beforeMarker(SlMarker.TRIGGER_FLASH) }
    }

    @Test
    fun rejectUntrustedDependencyOrMissingSymbol(@TempDir sdk: Path) {
        assertFailsWith<UnsatisfiedLinkError> { StreamlineRaw(SymbolLookup { Optional.empty() }) }
        val root = Files.createDirectories(sdk.resolve("bin/x64"))
        assertFailsWith<IllegalArgumentException> { verifiedPlugins(sdk, false, false) }
        Files.writeString(root.resolve("sl.interposer.dll"), "version https://git-lfs.github.com/spec/v1")
        val rejection = assertFailsWith<IllegalArgumentException> { verifiedPlugins(sdk, true, true) }
        assertTrue(rejection.message.orEmpty().contains("SHA-256"))
    }

    @Test
    fun dynamicModeMatrixAndMultiplierLimits() {
        val capability = SlDlssGState(0uL, 0, 720, 0, 3, false, MemorySegment.NULL, 0uL, true, 0)
        val dynamic = SlDlssGOptions(SlDlssGMode.DYNAMIC)
        dynamic.validate(SlBackend.D3D12, capability, true)
        assertFailsWith<IllegalArgumentException> { dynamic.validate(SlBackend.VULKAN, capability, true) }
        assertFailsWith<IllegalStateException> { dynamic.validate(SlBackend.D3D12, capability.copy(isDynamicMfgSupported = false), true) }
        val multi = SlDlssGOptions(SlDlssGMode.ON, 3)
        multi.validate(SlBackend.VULKAN, capability, true)
        assertFailsWith<IllegalStateException> { multi.validate(SlBackend.D3D12, null, true) }
        assertFailsWith<IllegalStateException> { multi.validate(SlBackend.D3D12, capability, false) }
        assertFailsWith<IllegalStateException> { multi.copy(numFramesToGenerate = 4).validate(SlBackend.D3D12, capability, true) }
        assertFailsWith<IllegalArgumentException> { multi.copy(queueParallelismMode = SlQueueParallelism.BLOCK_NO_QUEUES).validate(SlBackend.D3D12, capability, true) }
        assertFailsWith<IllegalArgumentException> { multi.copy(flags = 32) }
        assertFailsWith<IllegalArgumentException> { multi.copy(flags = SlDlssGFlags.DYNAMIC_RESOLUTION_ENABLED) }
    }

    @Test
    fun rowMajorCameraAndJitterDoNotAlias() {
        val projection = FloatArray(16) { it.toFloat() }
        fun values(matrix: FloatArray, scale: Float = 1f / 1280) = SlConstants(
            matrix, FloatArray(16) { it + 16f }, FloatArray(16) { it + 32f }, FloatArray(16) { it + 48f },
            -.375f, .125f, scale, 1f / 720, .01f, 250f, .9f, 16f / 9f, true,
        )
        assertFailsWith<IllegalArgumentException> { values(FloatArray(15)) }
        assertFailsWith<IllegalArgumentException> { values(projection, 0f) }
        Arena.ofConfined().use { scope ->
            val data = scope.allocate(CslConstants.layout)
            values(projection).write(data)
            val c = NPointer<CslConstants>(data.address())
            assertEquals(-.375f, c.jitterX)
            assertEquals(.125f, c.jitterY)
            assertEquals(1u, c.reset)
            assertEquals(1f / 1280, c.mvScaleX)
            assertEquals(1f / 720, c.mvScaleY)
            for ((index, p) in listOf(c.cameraViewToClip, c.clipToCameraView, c.clipToPrevClip, c.prevClipToClip).withIndex()) {
                val bytes = data.asSlice(p._address - data.address(), 64)
                assertContentEquals(FloatArray(16) { (16 * index + it).toFloat() }, bytes.toArray(JAVA_FLOAT))
            }
            projection[1] = Float.NaN
            assertFailsWith<IllegalArgumentException> { values(projection).write(data) }
        }
    }
}
