package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.Frame
import net.echonolix.caelum.upscaling.scene.Scene
import net.echonolix.caelum.upscaling.scene.Size
import kotlin.math.*

/** Compares linear HDR images in the reference camera. The reference supplies the
 * edge and disocclusion masks, independently of the denoiser's output or motion vectors. */
internal class RayVerifier(private val requireImprovement: Boolean) {
    private val ids = mutableListOf<Int>()
    private var previousSize: Size? = null
    private var previous: FloatArray? = null
    private var beforeCut: FloatArray? = null
    private var stationary: Stationary? = null
    private val errors = Errors()
    private val edges = Edges()
    private val motion = History()
    private val cuts = linkedMapOf<Int, History>()
    private var worstTrail = 0.0

    fun sample(frame: Frame, noisy: Image, reconstructed: Image, reference: Image): Map<String, Any?> {
        require(frame.id >= 0 && (ids.isEmpty() || frame.id > ids.last())) { "Ray samples must be in increasing frame order" }
        require(noisy.size == frame.input && reconstructed.size == frame.output && reference.size == frame.output) {
            "Expected noisy ${frame.input}, reconstructed and reference ${frame.output}"
        }
        val grid = Grid(frame.output)
        val raw = grid.read(noisy, "noisy")
        val output = grid.read(reconstructed, "reconstructed")
        val target = grid.read(reference, "reference")
        val old = previous.takeIf { previousSize == frame.output && !frame.reset }
        val cut = if (frame.id in recoveryFrames && previousSize == frame.output) beforeCut else null
        val error = Errors()
        val edge = Edges()
        val trail = History()
        val residual = History()
        for (y in 0 until grid.rows) {
            for (x in 0 until grid.cols) {
                val i = 3 * (y * grid.cols + x)
                error.pixel(i, raw, output, target)
                if (x > 0) edge.pair(i - 3, i, grid.step, raw, output, target)
                if (y > 0) edge.pair(i - 3 * grid.cols, i, grid.step, raw, output, target)
                if (frame.id >= 32 && old != null && red(old, i) > 0.28f && red(target, i) < 0.12f) {
                    trail.pixel(i, old, target, raw, output)
                }
                if (cut != null) residual.pixel(i, cut, target, raw, output)
            }
        }
        if (frame.id in staticFrames) {
            val stats = stationary ?: Stationary(grid).also { stationary = it }
            require(stats.grid.size == grid.size) { "Static reference resolution changed" }
            stats.add(raw, output, target)
        }
        if (frame.id == 63) beforeCut = target
        if (frame.id in recoveryFrames) cuts[frame.id] = residual
        if (frame.id >= 71) beforeCut = null
        previous = target
        previousSize = frame.output
        ids += frame.id
        errors.add(error)
        edges.add(edge)
        motion.add(trail)
        if (trail.count >= 8) worstTrail = max(worstTrail, trail.output / trail.count)
        return linkedMapOf<String, Any?>(
            "frame" to frame.id, "width" to frame.output.width, "height" to frame.output.height,
            "inputWidth" to frame.input.width, "inputHeight" to frame.input.height, "step" to grid.step,
            "staticSample" to (frame.id in staticFrames),
        ).apply {
            putAll(error.report())
            putAll(edge.report())
            putAll(trail.report("trail"))
            putAll(residual.report("cut"))
        }
    }

    fun finish(): Map<String, Any?> {
        check(ids.isNotEmpty()) { "No ray readbacks" }
        val complete = ids.last() >= 119
        if (complete) check(ids.containsAll(required)) { "Missing ray samples ${required - ids.toSet()}" }
        val temporal = stationary?.result()
        val summary = linkedMapOf<String, Any?>(
            "completeSequence" to complete, "requireImprovement" to requireImprovement,
            "sampleFrames" to ids.toList(), "staticFrames" to (stationary?.count ?: 0),
            "staticPixels" to temporal?.pixels, "noisyTemporalVariance" to temporal?.raw,
            "reconstructedTemporalVariance" to temporal?.output, "referenceTemporalVariance" to temporal?.reference,
            "worstTrail" to worstTrail, "cutFrames" to cuts.map { (id, history) -> history.report("cut") + ("frame" to id) },
        ).apply {
            putAll(errors.report())
            putAll(edges.report())
            putAll(motion.report("trail"))
        }
        // A short smoke run checks image validity and reports only metrics it can observe.
        if (!complete) return summary
        val failures = mutableListOf<String>()
        if (temporal == null || temporal.pixels < 16 || temporal.raw < 1e-9) failures += "no measurable stationary noise"
        if (edges.count < 16) failures += "no reference edges"
        if (motion.count < 8) failures += "no disocclusion samples"
        if (cuts.values.any { it.count < 8 }) failures += "no visible camera cut"
        if (requireImprovement) {
            // A bilinear blit can differ from the float CPU control by one binary16 rounding step.
            if (errors.change <= 1e-6 * errors.inputEnergy) failures += "noisy input pass-through"
            if (temporal != null && temporal.output > 0.90 * temporal.raw) failures += "stationary variance"
            if (errors.output > 1.15 * 1.15 * errors.raw) failures += "linear RGB error"
            if (edges.outputContrast < max(0.20 * edges.count, 0.50 * edges.rawContrast)) failures += "blurred edges"
            if (edges.outputBias > 1.50 * edges.rawBias + 0.35 * edges.count) failures += "edge displacement"
            if (motion.stale(0.35) || worstTrail > 0.70) failures += "motion history"
            for ((id, history) in cuts) {
                if (history.stale(if (id == 64) 0.45 else 0.30)) failures += "cut history at $id"
            }
        }
        check(failures.isEmpty()) { "Ray checks failed: $failures. Measurements $summary" }
        return summary
    }

    // Scan every source pixel for invalid values. Keep a fixed display-space grid
    // across samples, limiting retained history to about 960 columns at common sizes.
    private class Grid(val size: Size) {
        val step = (size.width + 959) / 960
        val cols = (size.width + step - 1) / step
        val rows = (size.height + step - 1) / step

        fun read(image: Image, label: String): FloatArray {
            require(image.format == Pixels.HDR) { "Expected RGBA16F $label, got ${image.format}" }
            var lit = false
            for (y in 0 until image.height) for (x in 0 until image.width) for (c in 0..2) {
                val value = image.channel(x, y, c)
                check(value.isFinite() && value != Scene.SENTINEL) { "Invalid $label RGB ($x,$y,$c) = $value" }
                if (value > 0f) lit = true
            }
            check(lit) { "Black $label frame" }
            val pixels = FloatArray(cols * rows * 3)
            var i = 0
            for (y in 0 until rows) for (x in 0 until cols) {
                val sx = min(size.width - 1, x * step + step / 2)
                val sy = min(size.height - 1, y * step + step / 2)
                for (c in 0..2) pixels[i++] = bilinear(image, size, sx, sy, c)
            }
            return pixels
        }
    }

    private class Errors {
        var raw = 0.0
        var output = 0.0
        var change = 0.0
        var inputEnergy = 0.0
        var count = 0L

        fun pixel(i: Int, noisy: FloatArray, result: FloatArray, reference: FloatArray) {
            for (c in i..i + 2) {
                val a = noisy[c].toDouble() - reference[c]
                val b = result[c].toDouble() - reference[c]
                raw += a * a
                output += b * b
                change += (a - b) * (a - b)
                inputEnergy += noisy[c].toDouble() * noisy[c]
            }
            count += 3
        }

        fun add(other: Errors) {
            raw += other.raw
            output += other.output
            change += other.change
            inputEnergy += other.inputEnergy
            count += other.count
        }

        fun report() = mapOf(
            "gridPixels" to count / 3, "noisyRmse" to sqrt(raw / count),
            "reconstructedRmse" to sqrt(output / count), "changeFromNoisyRmse" to sqrt(change / count),
            "noisyRms" to sqrt(inputEnergy / count),
        )
    }

    private class Edges {
        var rawContrast = 0.0
        var outputContrast = 0.0
        var rawBias = 0.0
        var outputBias = 0.0
        var count = 0L

        // Fit the local step in RGB along the reference gradient. Opposite-signed
        // slopes and unrelated high-frequency noise cannot restore aligned contrast.
        fun pair(a: Int, b: Int, step: Int, raw: FloatArray, output: FloatArray, reference: FloatArray) {
            var power = 0.0
            var level = 0.0
            var rawSlope = 0.0
            var outputSlope = 0.0
            var rawOffset = 0.0
            var outputOffset = 0.0
            for (c in 0..2) {
                val left = reference[a + c].toDouble()
                val right = reference[b + c].toDouble()
                val gradient = right - left
                power += gradient * gradient
                level = max(level, max(abs(left), abs(right)))
                rawSlope += gradient * (raw[b + c] - raw[a + c])
                outputSlope += gradient * (output[b + c] - output[a + c])
                rawOffset += gradient * (raw[a + c] + raw[b + c] - left - right)
                outputOffset += gradient * (output[a + c] + output[b + c] - left - right)
            }
            val minimum = 0.12 + 0.08 * level
            if (power < minimum * minimum) return
            rawContrast += (rawSlope / power).coerceIn(-2.0, 2.0)
            outputContrast += (outputSlope / power).coerceIn(-2.0, 2.0)
            rawBias += step * min(2.0, 0.5 * abs(rawOffset) / power)
            outputBias += step * min(2.0, 0.5 * abs(outputOffset) / power)
            count++
        }

        fun add(other: Edges) {
            rawContrast += other.rawContrast
            outputContrast += other.outputContrast
            rawBias += other.rawBias
            outputBias += other.outputBias
            count += other.count
        }

        fun report() = mapOf(
            "edgeSamples" to count, "noisyEdgeContrast" to mean(rawContrast, count),
            "reconstructedEdgeContrast" to mean(outputContrast, count), "noisyEdgeBiasPx" to mean(rawBias, count),
            "reconstructedEdgeBiasPx" to mean(outputBias, count),
        )
    }

    private class History {
        var count = 0L
        var raw = 0.0
        var output = 0.0

        // The projection onto old - current estimates how much old color remains
        // at a changed pixel. Ignore changes too weak to separate from sampling noise.
        fun pixel(i: Int, old: FloatArray, current: FloatArray, noisy: FloatArray, result: FloatArray) {
            var power = 0.0
            var rawDot = 0.0
            var outputDot = 0.0
            for (c in i..i + 2) {
                val change = old[c].toDouble() - current[c]
                power += change * change
                rawDot += change * (noisy[c] - current[c])
                outputDot += change * (result[c] - current[c])
            }
            if (power < 0.04) return
            raw += (rawDot / power).coerceIn(0.0, 1.0)
            output += (outputDot / power).coerceIn(0.0, 1.0)
            count++
        }

        fun add(other: History) {
            raw += other.raw
            output += other.output
            count += other.count
        }

        fun stale(limit: Double): Boolean = output > max(limit * count, raw + 0.16 * count)

        fun report(prefix: String) = mapOf(
            "${prefix}Pixels" to count, "${prefix}NoisyLeak" to mean(raw, count), "${prefix}ReconstructedLeak" to mean(output, count),
        )
    }

    private data class Variance(val pixels: Int, val raw: Double, val output: Double, val reference: Double)

    private class Stationary(val grid: Grid) {
        private val pixels = grid.rows * grid.cols
        private val mean = FloatArray(pixels * 3)
        private val m2 = FloatArray(pixels * 3)
        var count = 0

        fun add(raw: FloatArray, output: FloatArray, target: FloatArray) {
            count++
            for (i in 0 until pixels) {
                val base = i * 3
                accumulate(base, luminance(raw, base))
                accumulate(base + 1, luminance(output, base))
                accumulate(base + 2, luminance(target, base))
            }
        }

        private fun accumulate(index: Int, value: Float) {
            val delta = value - mean[index]
            mean[index] += delta / count
            m2[index] += delta * (value - mean[index])
        }

        fun result(): Variance? {
            if (count < 2) return null
            var used = 0
            var raw = 0.0
            var output = 0.0
            var reference = 0.0
            for (y in 1 until grid.rows - 1) for (x in 1 until grid.cols - 1) {
                val i = (y * grid.cols + x) * 3
                val center = mean[i + 2]
                val tolerance = 0.02f + 0.15f * abs(center)
                if (m2[i + 2] > (count - 1) * tolerance * tolerance) continue
                // Exclude reference boundaries where camera jitter alone induces flicker.
                if (abs(center - mean[i - 1]) > tolerance || abs(center - mean[i + 5]) > tolerance ||
                    abs(center - mean[i + 2 - 3 * grid.cols]) > tolerance ||
                    abs(center - mean[i + 2 + 3 * grid.cols]) > tolerance) continue
                raw += m2[i]
                output += m2[i + 1]
                reference += m2[i + 2]
                used++
            }
            if (used == 0) return null
            val divisor = (count - 1.0) * used
            return Variance(used, raw / divisor, output / divisor, reference / divisor)
        }
    }

    private companion object {
        val staticFrames = setOf(16, 20, 24, 28, 31)
        val recoveryFrames = setOf(64, 65, 67, 71)
        val required = staticFrames + recoveryFrames + setOf(0, 32, 40, 55, 63, 79, 80, 95, 96, 119)

        fun red(rgb: FloatArray, i: Int): Float {
            val other = max(rgb[i + 1], rgb[i + 2])
            return (rgb[i] - other) / (0.1f + abs(rgb[i]) + abs(other))
        }

        fun luminance(rgb: FloatArray, i: Int): Float = 0.2126f * rgb[i] + 0.7152f * rgb[i + 1] + 0.0722f * rgb[i + 2]

        fun mean(total: Double, n: Long): Double? = if (n > 0) total / n else null
    }
}
