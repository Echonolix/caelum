package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.math.*
import kotlin.test.*

class VerifierTest {
    private val display = Size(640, 360)
    private val input = Size(320, 180)
    private val config = Configuration(display, Quality.QUALITY)
    private val frame = Frame(32, config, input, Jitter(0f, 0f), View.OUTPUT, true)

    private fun pixels(size: Size, format: Pixels): Image {
        val width = size.width * format.bytes
        return Image(size, format, 1L, width, ByteArray(width * size.height))
    }

    private fun Image.half(x: Int, y: Int, channel: Int, value: Float) {
        val offset = (y * width + x) * format.bytes + channel * 2
        val bits = java.lang.Float.floatToFloat16(value).toInt()
        data[offset] = bits.toByte()
        data[offset + 1] = (bits shr 8).toByte()
    }

    // A deliberately small fixture with flat swatches and a two-pixel stripe
    // pattern. It does not invoke the shader, CPU projection or verifier filter.
    private fun swatches(size: Size): Image = pixels(size, Pixels.HDR).apply {
        for (y in 0 until height) for (x in 0 until width) {
            val u = x * 320 / width
            val v = y * 180 / height
            val mask = when {
                u < 14 && v < 11 -> 1
                u > 303 && v < 11 -> 2
                u < 14 && v > 167 -> 4
                u > 303 && v > 167 -> 3
                u in 145..175 && v in 12..24 -> 6
                u in 111..153 && v in 68..112 -> 1
                u in 20..82 && x and 1 == 0 -> 2
                else -> 0
            }
            for (c in 0..2) half(x, y, c, if (mask and (1 shl c) != 0) 1f else 0f)
        }
    }

    private fun sample(): Capture {
        val color = swatches(input)
        val output = swatches(display)
        val motion = pixels(input, Pixels.MOTION)
        val depth = pixels(input, Pixels.DEPTH)
        val depths = ByteBuffer.wrap(depth.data).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until 180) for (x in 0 until 320) {
            val front = x in 111..153 && y in 68..112
            depths.putFloat(if (front) 0.96972f else 0.991f)
            motion.half(x, y, 0, if (front) -4f else 0f)
        }
        val present = pixels(display, Pixels.RGBA)
        for (y in 0 until 360) for (x in 0 until 640) {
            for (c in 0..2) {
                val value = output.channel(x, y, c)
                present.data[(y * 640 + x) * 4 + c] = if (value == 0f) 0 else 186.toByte()
            }
        }
        return Capture(color, motion, depth, output, present)
    }

    @Test
    fun rejectsBlankMasksAndWrongMaterialCoverage() {
        val pane = frame.copy(reactive = true)
        val mask = pixels(input, Pixels.MASK)
        val images = sample().copy(reactive = mask)
        fun verify(source: ReactiveMask) = Verifier(null, source).verify(pane, Mode.FSR, images)
        assertFailsWith<IllegalStateException> { verify(ReactiveMask.SDK) }
        mask.data[99 * input.width + 252] = 161.toByte()
        assertFailsWith<IllegalStateException> { verify(ReactiveMask.MATERIAL) }
        for (y in 76..122) for (x in 227..278) mask.data[y * input.width + x] = 161.toByte()
        verify(ReactiveMask.MATERIAL)
        mask.data.fill(255.toByte())
        assertFailsWith<IllegalStateException> { verify(ReactiveMask.SDK) }
    }

    @Test
    fun detectsUnwrittenBlackAndNonFiniteOutput() {
        val good = sample()
        Verifier(null).verify(frame, Mode.XESS, good)
        val output = good.output!!
        for (bad in listOf(-16f, Float.NaN, Float.POSITIVE_INFINITY)) {
            output.half(108, 100, 0, bad)
            assertFailsWith<IllegalStateException> { Verifier(null).verify(frame, Mode.XESS, good) }
        }
        output.data.fill(0)
        assertFailsWith<IllegalStateException> { Verifier(null).verify(frame, Mode.XESS, good) }
    }

    @Test
    fun rejectsWrongDirectionStaleColorAndReplayedOutput() {
        val image = sample()
        val verifier = Verifier(null)
        verifier.verify(frame, Mode.XESS, image)
        assertFailsWith<IllegalStateException> { verifier.verify(frame.copy(id = 33), Mode.XESS, image) }
        assertFailsWith<IllegalStateException> { Verifier(null).verify(frame.copy(id = 64), Mode.XESS, image) }
        for (x in 111..153) image.motion.half(x, 90, 0, 4f)
        assertFailsWith<IllegalStateException> { Verifier(null).verify(frame, Mode.XESS, image) }
    }

    @Test
    fun rejectsBilinearSubstitutionAndWrongDisplayResource() {
        val images = sample()
        val output = images.output!!
        // Exact 2x interpolation by four integer weights, independent of the verifier.
        for (y in 0 until 360) for (x in 0 until 640) {
            val i = (x - 1).floorDiv(2)
            val j = (y - 1).floorDiv(2)
            val a = if (x % 2 == 0) 3 else 1
            val b = if (y % 2 == 0) 3 else 1
            for (c in 0..2) {
                fun at(dx: Int, dy: Int): Float = images.input.channel((i + dx).coerceIn(0, 319), (j + dy).coerceIn(0, 179), c)
                val value = ((4 - a) * (4 - b) * at(0, 0) + a * (4 - b) * at(1, 0) +
                    (4 - a) * b * at(0, 1) + a * b * at(1, 1)) / 16f
                output.half(x, y, c, value)
            }
        }
        val error = assertFailsWith<IllegalStateException> { Verifier(null).verify(frame, Mode.DLSS, images) }
        assertContains(error.message.orEmpty(), "bilinear control")
        val mixed = sample()
        mixed.present.data.fill(0)
        val mismatch = assertFailsWith<IllegalStateException> { Verifier(null).verify(frame, Mode.FSR, mixed) }
        assertContains(mismatch.message.orEmpty(), "Wrong image displayed")
    }

    @Test
    fun enforcesResetsRowPitchAndFrameConstants() {
        verifyResets(120, listOf(0, 64, 80, 96))
        assertFailsWith<IllegalStateException> { verifyResets(120, listOf(0, 80, 96)) }
        assertFailsWith<IllegalStateException> { verifyResets(120, listOf(0, 32, 64, 80, 96)) }
        assertFailsWith<IllegalArgumentException> { Image(input, Pixels.HDR, 1L, 32, ByteArray(320 * 180 * 8)) }
        assertEquals(Scene.CONSTANT_BYTES, frame.constants(true).size * 4)
        assertEquals(4.0, (frame.boxAt(32) - frame.boxAt(31)) * frame.focal / 3.2, 0.0001)
        assertEquals(0.0, (frame.boxAt(31) - frame.boxAt(30)) * frame.focal / 3.2, 0.0001)
        val phases = (0 until 32).map { Scene.halton(it, input, display) }
        assertEquals(32, phases.toSet().size)
        assertEquals(phases[0], Scene.halton(32, input, display))
    }

    @Test
    fun unwindsPartialSetupInReverseAndRetainsTheFailure() {
        val calls = mutableListOf<String>()
        val life = Lifetime()
        val outer = assertFailsWith<IllegalStateException> {
            life.use {
                it.defer { calls += "device" }
                it.defer { calls += "effect"; error("cleanup") }
                it.defer { calls += "drain" }
                error("setup")
            }
        }
        life.close()
        assertEquals("setup", outer.message)
        assertEquals("cleanup", outer.suppressed.single().message)
        assertEquals(listOf("drain", "effect", "device"), calls)
        assertFalse(life.arena.scope().isAlive)
    }

    @Test
    fun filePathsAreStringsInEvidence() {
        val path = Path.of("test", "runtime.dll")
        assertEquals(json(path.toString()), json(path))
    }
}
