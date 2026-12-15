package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import kotlin.math.*
import kotlin.test.*

class RayVerifierTest {
    private val frames = listOf(0, 16, 20, 24, 28, 31, 32, 40, 55, 63, 64, 65, 67, 71, 79, 80, 95, 96, 119)

    private enum class Variant { DENOISED, RAW, TRAIL, STALE_CUT, BLUR }

    private fun frame(id: Int): Frame {
        val size = if (id < 96) Size(128, 80) else Size(96, 60)
        return Frame(
            id, Configuration(size, Quality.QUALITY), Size(size.width / 2, size.height / 2),
            Jitter(0f, 0f), View.OUTPUT, true,
        )
    }

    private inline fun image(size: Size, pixel: (Int, Int, Int) -> Float): Image {
        val bytes = ByteArray(size.width * size.height * 8)
        var i = 0
        for (y in 0 until size.height) for (x in 0 until size.width) for (c in 0..3) {
            val half = java.lang.Float.floatToFloat16(if (c == 3) 1f else pixel(x, y, c)).toInt()
            bytes[i++] = half.toByte()
            bytes[i++] = (half shr 8).toByte()
        }
        return Image(size, Pixels.HDR, 1L, size.width * 8, bytes)
    }

    // A diagonal red object moving over a striped wall and quiet blue patches.
    // No production scene geometry, jitter, sampling shader or classifier is used.
    private fun radiance(id: Int, x: Int, y: Int, c: Int): Float {
        val left = if (id < 64) 40 + (id - 31).coerceAtLeast(0) else 70 - (id - 64) / 2
        if (y in 17..43 && x - left - y / 4 in 0..18) return if (c == 0) 1.75f else 0.07f
        if (x in 4..35 && (x / 3) % 2 == 0) return if (c == 2) 1.15f else 0.64f
        val base = if (id < 64) 0.14f else 0.42f
        return base + 0.065f * c + if (y > 54) 0.10f else 0f
    }

    private fun noisy(f: Frame) = image(f.input) { x, y, c ->
        radiance(f.id, 2 * x, 2 * y, c) + 0.012f * ((x * 7 + y * 19 + f.id * 11) % 17 - 8)
    }

    // Independent integer-weight two-to-one expansion, rounded to the storage format.
    private fun expand(f: Frame, source: Image) = image(f.output) { x, y, c ->
        val startX = (x - 1).floorDiv(2)
        val startY = (y - 1).floorDiv(2)
        val wx = if (x % 2 == 0) 3 else 1
        val wy = if (y % 2 == 0) 3 else 1
        fun tap(dx: Int, dy: Int) = source.channel(
            (startX + dx).coerceIn(0, source.width - 1), (startY + dy).coerceIn(0, source.height - 1), c,
        )
        ((4 - wx) * (4 - wy) * tap(0, 0) + wx * (4 - wy) * tap(1, 0) +
            (4 - wx) * wy * tap(0, 1) + wx * wy * tap(1, 1)) / 16f
    }

    private fun sequence(variant: Variant, requireImprovement: Boolean = true): Map<String, Any?> {
        val verifier = RayVerifier(requireImprovement)
        var previous = 0
        for (id in frames) {
            val frame = frame(id)
            val input = noisy(frame)
            val target = image(frame.output) { x, y, c -> radiance(id, x, y, c) }
            val result = if (variant == Variant.RAW) expand(frame, input) else image(frame.output) { x, y, c ->
                when {
                    variant == Variant.TRAIL && id in 32..63 && radiance(previous, x, y, 0) > 1f ->
                        radiance(previous, x, y, c)
                    variant == Variant.STALE_CUT && id in 64..65 -> radiance(63, x, y, c)
                    variant == Variant.BLUR -> {
                        var sum = 0f
                        for (offset in -5..5) sum += radiance(id, (x + offset).coerceIn(0, frame.output.width - 1), y, c)
                        sum / 11f
                    }
                    else -> radiance(id, x, y, c) + (id % 3 - 1) * 0.002f
                }
            }
            val metrics = verifier.sample(frame, input, result, target)
            assertEquals(id, metrics["frame"])
            if (id == 64) {
                assertTrue((metrics["cutPixels"] as Long) > 100)
                if (variant == Variant.STALE_CUT) assertEquals(1.0, metrics["cutReconstructedLeak"])
            }
            previous = id
        }
        return verifier.finish()
    }

    @Test
    fun denoisedImageImprovesStaticVarianceAndFollowsTheMovingReference() {
        val result = sequence(Variant.DENOISED)
        assertEquals(true, result["completeSequence"])
        assertEquals(5, result["staticFrames"])
        assertTrue((result["staticPixels"] as Int) > 1000)
        assertTrue((result["noisyTemporalVariance"] as Double) > 0.0001)
        assertTrue((result["reconstructedTemporalVariance"] as Double) < 0.00001)
        assertEquals(0.0, result["referenceTemporalVariance"])
        assertTrue((result["reconstructedEdgeContrast"] as Double) in 0.99..1.01)
        assertTrue((result["reconstructedEdgeBiasPx"] as Double) < 0.02)
        assertTrue((result["trailPixels"] as Long) > 100)
        assertTrue((result["trailReconstructedLeak"] as Double) < 0.01)
        assertEquals(4, (result["cutFrames"] as List<*>).size)
    }

    @Test
    fun unprocessedControlCannotPassAsReconstruction() {
        val control = sequence(Variant.RAW, requireImprovement = false)
        assertEquals(false, control["requireImprovement"])
        assertTrue((control["changeFromNoisyRmse"] as Double) < 0.00025)
        val failure = assertFailsWith<IllegalStateException> { sequence(Variant.RAW) }
        assertContains(failure.message.orEmpty(), "noisy input pass-through")
        assertContains(failure.message.orEmpty(), "stationary variance")
    }

    @Test
    fun rejectsOldForegroundOnlyInUncoveredRegions() {
        val failure = assertFailsWith<IllegalStateException> { sequence(Variant.TRAIL) }
        assertContains(failure.message.orEmpty(), "motion history")
    }

    @Test
    fun rejectsHistoryCarriedAcrossCameraCutEvenIfItLaterRecovers() {
        val failure = assertFailsWith<IllegalStateException> { sequence(Variant.STALE_CUT) }
        assertContains(failure.message.orEmpty(), "cut history at 64")
        assertContains(failure.message.orEmpty(), "cut history at 65")
    }

    @Test
    fun rejectsOverBlurThatArtificiallyEliminatesFlicker() {
        val failure = assertFailsWith<IllegalStateException> { sequence(Variant.BLUR) }
        assertContains(failure.message.orEmpty(), "blurred edges")
    }

    @Test
    fun shortRunsReportOnlyMeasuredMetricsAndCannotImpersonateACompleteSequence() {
        val f = frame(0)
        val verifier = RayVerifier(true)
        val input = noisy(f)
        val output = expand(f, input)
        val reference = image(f.output) { x, y, c -> radiance(f.id, x, y, c) }
        val first = verifier.sample(f, input, output, reference)
        assertNull(first["trailReconstructedLeak"])
        val report = verifier.finish()
        assertEquals(false, report["completeSequence"])
        assertNull(report["noisyTemporalVariance"])
        assertFailsWith<IllegalArgumentException> { verifier.sample(f, input, output, reference) }
        verifier.sample(f.copy(id = 119), input, output, reference)
        assertFailsWith<IllegalStateException> { verifier.finish() }
    }

    @Test
    fun checksAllRgbPixelsAndRejectsNonFiniteSentinelOrWrongExtent() {
        val f = frame(0).copy(config = Configuration(Size(966, 32), Quality.BALANCED))
        val input = noisy(f)
        val target = image(f.output) { _, _, _ -> 0.25f }
        val verifier = RayVerifier(false)
        val black = image(f.output) { _, _, _ -> 0f }
        assertFailsWith<IllegalArgumentException> { verifier.sample(f, input, input, target) }
        assertFailsWith<IllegalStateException> { verifier.sample(f, input, black, target) }
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Scene.SENTINEL)) {
            // Pixel zero falls outside the downsampled comparison grid.
            val bad = image(f.output) { x, y, c -> if (x == 0 && y == 0 && c == 2) invalid else 0.25f }
            assertFailsWith<IllegalStateException> { verifier.sample(f, input, bad, target) }
            assertFailsWith<IllegalStateException> { verifier.sample(f, input, target, bad) }
        }
    }
}
