package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.RayLayers
import net.echonolix.caelum.upscaling.scene.Size
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED
import java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED

internal enum class Pixels(val bytes: Int) {
    HDR(8), HDR32(16), MOTION(4), DEPTH(4), RGBA(4), BGRA(4), MASK(1),
}

/** A completed copy. Data is tightly packed, rowPitch records the original GPU footprint. */
internal class Image(
    val size: Size,
    val format: Pixels,
    val id: Long,
    val rowPitch: Int,
    val data: ByteArray,
) {
    val width get() = size.width
    val height get() = size.height
    private val memory = MemorySegment.ofArray(data)

    init {
        require(rowPitch >= width * format.bytes && data.size == width * height * format.bytes)
    }

    fun channel(x: Int, y: Int, component: Int): Float {
        val offset = (y * width + x) * format.bytes
        return when (format) {
            Pixels.DEPTH -> memory.get(JAVA_FLOAT_UNALIGNED, offset.toLong())
            Pixels.HDR32 -> memory.get(JAVA_FLOAT_UNALIGNED, offset + 4L * component)
            Pixels.MASK -> (data[offset].toInt() and 255) / 255f
            Pixels.MOTION, Pixels.HDR ->
                java.lang.Float.float16ToFloat(memory.get(JAVA_SHORT_UNALIGNED, offset + 2L * component))
            Pixels.RGBA -> (data[offset + component].toInt() and 255) / 255f
            Pixels.BGRA -> (data[offset + 2 - component].toInt() and 255) / 255f
        }
    }
}

internal data class Capture(
    val input: Image,
    val motion: Image,
    val depth: Image,
    val output: Image?,
    val present: Image,
    val reactive: Image? = null,
    val rays: RayLayers<Image>? = null,
    val original: Image? = null,
)
