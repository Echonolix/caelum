package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.file.Path
import java.util.zip.CRC32C
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.math.*

/** Checks actual GPU readbacks. Projections and display filtering below are
 * intentionally independent of the GPU constants and shader implementation. */
internal class Verifier(private val directory: Path?, private val maskSource: ReactiveMask = ReactiveMask.OFF) {
    private var previous: Long? = null

    fun verify(frame: Frame, mode: Mode, images: Capture): Map<String, Any?> {
        val (input, motion, depth, output, present) = images
        check(input.size == frame.input && motion.size == frame.input && depth.size == frame.input)
        check(present.size == frame.output && (output == null || output.size == frame.output))
        check(mode.accelerated == (output != null))
        val raw = output ?: input
        check((images.reactive != null) == frame.reactive)
        val maskValue = images.reactive?.let { mask ->
            check(mask.size == frame.input && mask.format == Pixels.MASK)
            val center = mask.channel((input.width * 0.79).toInt(), (input.height * 0.55).toInt(), 0)
            val outside = mask.channel(4, 4, 0)
            check(center > 0.1f && outside < 0.01f) {
                if (directory != null) save(directory, "failed-reactive-${frame.id}", mask)
                val changed = mask.data.count { it != 0.toByte() }
                "Incorrect $maskSource reactive mask, inside $center outside $outside, $changed nonzero bytes"
            }
            if (maskSource == ReactiveMask.MATERIAL) {
                check(abs(center - 0.63f) <= 1f / 255)
                val coverage = mask.data.count { it != 0.toByte() }.toDouble() / mask.data.size
                check(coverage in 0.038..0.046) { "Unexpected panel coverage $coverage" }
            }
            center
        }
        requireFinite(raw)
        verifyMarkers(raw, frame.cut)
        val x = projectedCenter(frame)
        val cx = (x * input.width).roundToInt()
        val cy = input.height / 2
        val z = depth.channel(cx, cy, 0)
        val zBackground = depth.channel(0, 0, 0)
        check(abs(z - (100f / 99.9f * (1f - 0.1f / 3.2f))) < 0.0002f && z < zBackground && zBackground < 1) {
            "Invalid depth ordering $z / $zBackground"
        }
        val expected = expectedMotion(frame, input, motion, cx, cy)
        val mv = motion.channel(cx, cy, 0)
        check(abs(motion.channel(0, 0, 0)) < 0.001f && abs(motion.channel(0, 0, 1)) < 0.001f)
        val observedX = blockCenter(raw, x)
        val crc = CRC32C().apply { update(raw.data) }.value
        check(previous != crc || frame.id <= 31 || frame.paused) { "Motion frame ${frame.id} replayed a previous output" }
        previous = crc
        val difference = if (output != null) detailDifference(input, output) else 0.0
        if (frame.view == View.OUTPUT) verifyDisplay(raw, present, frame.hud, frame.paused)
        if (directory != null) {
            val path = directory.resolve("images").resolve(frame.id.toString().padStart(4, '0')).createDirectories()
            save(path, "input", input)
            save(path, "motion", motion)
            save(path, "depth", depth)
            save(path, "present", present)
            if (images.reactive != null) save(path, "reactive", images.reactive)
            if (output != null) save(path, "sr", output)
            if (input.size != frame.output) save(path, "bilinear", input, frame.output)
        }
        return mapOf(
            "frame" to frame.id, "motionX" to mv, "expectedMotionX" to expected, "depth" to z,
            "backgroundDepth" to zBackground, "centroidX" to observedX, "projectedX" to x * raw.width,
            "maskValue" to maskValue,
            "detailDifference" to difference, "inputPitch" to input.rowPitch, "outputPitch" to raw.rowPitch,
            "outputFormat" to raw.format,
            "presentPitch" to present.rowPitch, "crc32c" to crc, "width" to raw.width, "height" to raw.height,
        )
    }

    private fun expectedMotion(frame: Frame, input: Image, motion: Image, cx: Int, cy: Int): Double {
        val mv = motion.channel(cx, cy, 0)
        val expected = when {
            frame.paused -> 0.0
            frame.hud && frame.id > 96 -> {
                val phase = (frame.id - 96) % 96
                (if (phase in 1..48) -1.0 else 1.0) * input.width / 96.0
            }
            frame.id in 32..47 -> -4.0
            frame.id in 48..63 -> -4.0 + input.height * 0.5 / tan(PI / 6) * 0.0125 / 3.2
            frame.id <= 31 || frame.id in listOf(64, 80, 96) -> 0.0
            ((frame.id - 64) % 100) in 1..50 -> 2.0
            else -> -2.0
        }
        check(abs(expected - mv) <= 0.025 && abs(motion.channel(cx, cy, 1)) <= 0.005f) {
            "Unexpected block motion $mv at ${frame.id}, expected $expected"
        }
        return expected
    }

    fun verifyRays(frame: Frame, options: Options, capture: Capture, verifier: RayVerifier): Map<String, Any?> {
        val layers = checkNotNull(capture.rays)
        val noisy = capture.original ?: capture.input
        val result = capture.output ?: capture.input
        val reference = layers.reference
        check((options.ray == RayMode.FSR) == (capture.original != null))
        check((capture.output != null) == options.mode.accelerated && capture.present.size == frame.output)
        check(reference.id != result.id && reference.id != noisy.id)
        val center = (projectedCenter(frame) * noisy.width).roundToInt()
        val cy = noisy.height / 2
        val expected = expectedMotion(frame, noisy, capture.motion, center, cy)
        val z = capture.depth.channel(center, cy, 0)
        check(abs(z - 100f / 99.9f * (1f - 0.1f / 3.2f)) < 0.0002f) { "DXR/ray query foreground depth $z" }
        val amd = options.ray == RayMode.FSR
        val normal = layers.normals
        check(layers.diffuse.channel(center, cy, 0) in 0.87f..0.89f &&
            layers.specular.channel(center, cy, 0) in 0.089f..0.091f &&
            normal.channel(center, cy, if (amd) 2 else 3) in 0.25f..0.27f) { "Missing ray material at ($center, $cy)" }
        if (!amd) check(normal.channel(center, cy, 2) < -0.999f) { "Wrong front-face normal" }
        for (y in 0 until noisy.height step 7) {
            for (x in 0 until noisy.width step 7) {
                val distance = layers.distance.channel(x, y, 0)
                check(distance.isFinite() && distance > 0f && distance <= Scene.FAR)
                val nx = normal.channel(x, y, 0)
                val ny = normal.channel(x, y, 1)
                val nz = normal.channel(x, y, 2)
                if (amd) check(nx in 0f..1f && ny in 0f..1f && nz in 0f..1f)
                else check(abs(nx * nx + ny * ny + nz * nz - 1f) < 0.001f && normal.channel(x, y, 3) in 0f..1f)
                for (c in 0..2) {
                    check(layers.diffuse.channel(x, y, c) in 0f..1f && layers.specular.channel(x, y, c) in 0f..1f)
                }
            }
        }
        if (frame.view == View.OUTPUT) verifyDisplay(result, capture.present, false)
        val metrics = verifier.sample(frame, noisy, result, reference)
        if (directory != null) {
            val path = directory.resolve("images").resolve(frame.id.toString().padStart(4, '0')).createDirectories()
            save(path, "noisy", noisy)
            save(path, "reference", reference)
            save(path, "present", capture.present)
            if (capture.original != null) save(path, "composed", capture.input)
            if (capture.output != null) save(path, "reconstructed", result)
            if (frame.id in setOf(0, 40, 55, 64, 96)) {
                save(path, "diffuse", layers.diffuse)
                save(path, "specular", layers.specular)
                save(path, "normals", normal)
                save(path, "motion", capture.motion)
                save(path, "depth", capture.depth)
            }
        }
        return metrics + mapOf(
            "depth" to z, "expectedMotionX" to expected, "motionX" to capture.motion.channel(center, cy, 0),
            "hitDistance" to layers.distance.channel(center, cy, 0),
            "referenceSamples" to options.referenceSamples, "referenceCrc" to CRC32C().apply { update(reference.data) }.value,
            "outputCrc" to CRC32C().apply { update(result.data) }.value,
        )
    }

    private fun projectedCenter(frame: Frame): Double {
        val t = if (frame.paused) 55 else frame.id
        if (frame.hud && t >= 96) return 0.75 - abs((t - 96) % 96 - 48) / 96.0
        val zoom = 0.5 * frame.input.height / tan(PI / 6)
        val distance = if (t < 64) -0.65 - (t - 47).coerceIn(0, 16) * 0.0125 else 1.03 - 0.44
        val travel = if (t < 64) (t - 31).coerceIn(0, 32) * 4 else -2 * (50 - abs((t - 64) % 100 - 50))
        return 0.5 + (distance / 3.2 * zoom + travel) / frame.input.width
    }

    private fun blockCenter(image: Image, expected: Double): Double {
        val y = image.height / 2
        val radius = image.height * 0.5 / tan(PI / 6) * 0.44 / 3.2
        val x = expected * image.width
        var left = image.width
        var right = -1
        for (i in max(0, (x - radius * 1.5).toInt())..min(image.width - 1, (x + radius * 1.5).toInt())) {
            val r = image.channel(i, y, 0)
            if (r > 0.72f && r > 2.2 * image.channel(i, y, 1) && r > 2 * image.channel(i, y, 2)) {
                left = min(left, i)
                right = i
            }
        }
        val measured = (left + right + 1) * 0.5
        // Side faces extend beyond the front face when viewed obliquely.
        val allowance = 4.0 + 0.09 * max(0.0, abs(x - image.width / 2) - radius)
        check(right - left > 1.7 * radius && abs(measured - x) < allowance) {
            "Foreground is absent or misplaced, expected x=$x, measured $left..$right"
        }
        return measured
    }

    private fun requireFinite(raw: Image) {
        for (y in 0 until raw.height) {
            for (x in 0 until raw.width) {
                for (c in 0..2) {
                    val value = raw.channel(x, y, c)
                    check(value.isFinite() && value != Scene.SENTINEL) { "Invalid raw sample ($x,$y) = $value" }
                }
            }
        }
    }

    private fun verifyMarkers(image: Image, cut: Boolean) {
        fun checkColor(px: Float, py: Float, mask: Int) {
            val x = (image.width * px).toInt()
            val y = (image.height * py).toInt()
            for (channel in 0..2) {
                val value = image.channel(x, y, channel)
                check(if (mask and (1 shl channel) != 0) value > 0.52f else value < 0.24f) {
                    "Bad orientation or stale scene at ($x, $y) channel $channel = $value"
                }
            }
        }
        checkColor(0.02f, 0.03f, 1)
        checkColor(0.98f, 0.03f, 2)
        checkColor(0.02f, 0.97f, 4)
        checkColor(0.98f, 0.97f, 3)
        checkColor(0.5f, 0.098f, if (cut) 5 else 6)
    }

    private fun verifyDisplay(raw: Image, present: Image, hasUi: Boolean, paused: Boolean = false) {
        if (paused) {
            val y = (present.height * 0.45).toInt()
            val left = present.channel((present.width * 0.478).toInt(), y, 1)
            val right = present.channel((present.width * 0.522).toInt(), y, 1)
            check(left > 0.88f && right > 0.88f && present.channel(present.width / 2, y, 1) < 0.09f) {
                "Missing or misplaced pause menu"
            }
        }
        for (y in 1 until present.height step 17) {
            for (x in 1 until present.width step 13) {
                if (paused && (x + 0.5) / present.width in 0.355..0.645 &&
                    (y + 0.5) / present.height in 0.314..0.686) continue
                if (!paused && hasUi && (x + 0.5) / present.width in 0.079..0.281 &&
                    (y + 0.5) / present.height in 0.079..0.144) continue
                for (c in 0..2) {
                    val expected = tone(bilinear(raw, present.size, x, y, c)) * if (paused) 0.34 else 1.0
                    val value = present.channel(x, y, c) * 255
                    check(abs(expected - value) <= 3) {
                        "Wrong image displayed ($x, $y) channel $c expected $expected received $value"
                    }
                }
            }
        }
    }

    private fun detailDifference(input: Image, output: Image): Double {
        var error = 0.0
        var n = 0
        for (y in output.height * 39 / 100 until output.height * 60 / 100 step 3) {
            for (x in output.width / 16 until output.width / 4) {
                error += abs(output.channel(x, y, 1) - bilinear(input, output.size, x, y, 1))
                n++
            }
        }
        val difference = error / n
        check(difference > 0.0008) { "SDK output matches bilinear control ($difference)" }
        return difference
    }
}

internal fun bilinear(image: Image, size: Size, x: Int, y: Int, c: Int): Float {
    if (image.size == size) return image.channel(x, y, c)
    val u = (x + 0.5) / size.width * image.width - 0.5
    val v = (y + 0.5) / size.height * image.height - 0.5
    val i = floor(u).toInt()
    val j = floor(v).toInt()
    val x0 = max(0, i)
    val x1 = min(i + 1, image.width - 1)
    val y0 = max(0, j)
    val y1 = min(j + 1, image.height - 1)
    val a = image.channel(x0, y0, c) * (1 - u + i) + image.channel(x1, y0, c) * (u - i)
    val b = image.channel(x0, y1, c) * (1 - u + i) + image.channel(x1, y1, c) * (u - i)
    return (a * (1 - v + j) + b * (v - j)).toFloat()
}

private val toneMap = IntArray(65536) {
    val value = it / 8192.0
    ((value / (1 + value)).pow(1.0 / 2.2) * 255).roundToInt()
}

internal fun tone(v: Float): Int = if (v > 7.999f) ((v / (v + 1)).toDouble().pow(1.0 / 2.2) * 255).roundToInt()
    else toneMap[(v.coerceAtLeast(0f) * 8192).roundToInt()]

private fun save(directory: Path, name: String, image: Image, size: Size = image.size) {
    val png = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB)
    val data = (png.raster.dataBuffer as DataBufferInt).data
    for (y in 0 until size.height) {
        for (x in 0 until size.width) {
            var rgb = 0
            for (c in 0..2) {
                val sample = when (image.format) {
                    Pixels.MOTION -> if (c == 2) 0.5f else image.channel(x, y, c) * 0.08f + 0.5f
                    Pixels.DEPTH -> 1f / (100f - 99.9f * image.channel(x, y, c))
                    else -> bilinear(image, size, x, y, c)
                }
                val channel = if (image.format == Pixels.HDR || image.format == Pixels.HDR32) tone(sample)
                    else (sample.coerceIn(0f, 1f) * 255).roundToInt()
                rgb = (rgb shl 8) or channel
            }
            data[y * size.width + x] = rgb
        }
    }
    check(ImageIO.write(png, "png", directory.resolve("$name.png").toFile()))
}
