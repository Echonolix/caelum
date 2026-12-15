package net.echonolix.caelum.upscaling.scene

import kotlin.math.ceil
import kotlin.math.tan

internal data class Size(val width: Int, val height: Int) {
    init {
        require(width in 1..16384 && height in 1..16384) { "Invalid texture dimensions $width x $height" }
    }

    override fun toString(): String = "${width}x$height"

    companion object {
        fun parse(text: String): Size {
            val (w, h) = text.lowercase().split('x', limit = 2)
            return Size(w.toInt(), h.toInt())
        }
    }
}

internal enum class Backend { D3D12, VULKAN }
internal enum class Mode {
    NATIVE, BILINEAR, XESS, FSR, DLSS;

    val accelerated: Boolean get() = this != NATIVE && this != BILINEAR
}

internal enum class Quality { QUALITY, BALANCED, PERFORMANCE }
internal enum class View { OUTPUT, COLOR, MOTION, DEPTH }
internal data class Jitter(val x: Float, val y: Float) {
    init {
        require(x in -0.5f..0.5f && y in -0.5f..0.5f) { "Invalid sample offset ($x, $y)" }
    }
}

internal data class Configuration(val output: Size, val quality: Quality) {
    fun controlInput(mode: Mode, override: Size?): Size {
        if (mode == Mode.NATIVE) return output
        require(mode == Mode.BILINEAR)
        val ratio = when (quality) {
            Quality.QUALITY -> 1.5
            Quality.BALANCED -> 1.7
            Quality.PERFORMANCE -> 2.0
        }
        return override ?: Size((output.width / ratio).toInt(), (output.height / ratio).toInt())
    }
}

internal object Scene {
    const val NEAR = 0.1f
    const val FAR = 100f
    const val FOV = 1.0471976f
    const val FRAME_MS = 1000f / 60f
    const val CONSTANT_BYTES = 20 * Float.SIZE_BYTES
    const val SENTINEL = -16f
    val captures = setOf(0, 31, 32, 40, 55, 63, 64, 79, 80, 95, 96, 119)
    val resets = setOf(0, 64, 80, 96)

    fun configuration(frame: Int, initial: Size, quality: Quality): Configuration {
        val resized = if (initial == Size(1280, 720)) Size(960, 540) else Size(1280, 720)
        val second = if (quality == Quality.BALANCED) Quality.QUALITY else Quality.BALANCED
        return Configuration(if (frame < 96) initial else resized, if (frame < 80) quality else second)
    }

    fun halton(frame: Int, input: Size, display: Size): Jitter {
        val phases = ceil(8.0 * display.width / input.width * display.height / input.height).toInt()
        val index = frame % phases + 1
        return Jitter(radicalInverse(index, 2) - 0.5f, radicalInverse(index, 3) - 0.5f)
    }

    private fun radicalInverse(index: Int, base: Int): Float {
        var remaining = index
        var scale = 1f
        var sum = 0f
        while (remaining > 0) {
            scale /= base
            sum += (remaining % base) * scale
            remaining /= base
        }
        return sum
    }
}

internal data class Frame(
    val id: Int,
    val config: Configuration,
    val input: Size,
    val jitter: Jitter,
    val view: View,
    val capture: Boolean,
    val reactive: Boolean = false,
    val hud: Boolean = false,
    val rasterGrid: Int = 1,
    val paused: Boolean = false,
) {
    val output get() = config.output
    val reset get() = id in Scene.resets
    val focal = (0.5f * input.height) / tan(0.5f * Scene.FOV)
    val cut get() = id >= 64
    val previous get() = if (reset || paused) id else id - 1
    private val simulationId get() = if (paused) 55 else id

    fun cameraAt(time: Int): Float {
        val t = if (paused) simulationId else time
        return if (t >= 64) 0.44f else (t - 47).coerceIn(0, 16) * 0.0125f
    }

    fun boxAt(time: Int): Float {
        val t = if (paused) simulationId else time
        if (hud && t >= 96) {
            val phase = (t - 96) % 96
            val offset = (if (phase <= 48) phase else 96 - phase) - 24
            return cameraAt(t) + offset * input.width * 3.2f / (96f * focal)
        }
        val base = if (t >= 64) 1.03f else -0.65f
        val pixels = if (t >= 64) -2 * ((t - 64) % 100).let { if (it < 50) it else 100 - it }
            else 4 * (t - 31).coerceIn(0, 32)
        return base + pixels * 3.2f / focal
    }

    // The pixel shader evaluates the unjittered camera ray at pixel - jitter.
    fun constants(directOutput: Boolean, layer: Int = 0): FloatArray = floatArrayOf(
        input.width.toFloat(), input.height.toFloat(), output.width.toFloat(), output.height.toFloat(),
        jitter.x, jitter.y, boxAt(id), boxAt(previous), cameraAt(id), cameraAt(previous),
        focal, Scene.FAR, Scene.NEAR, if (cut) 1f else 0f, view.ordinal.toFloat(), if (directOutput) 1f else 0f,
        if (reactive) 1f else 0f, simulationId * 0.05235988f, if (paused && layer == 2) 3f else layer.toFloat(), rasterGrid.toFloat(),
    )
}
