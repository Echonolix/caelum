package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.Frame
import kotlin.math.roundToLong

internal const val IN_FLIGHT = 2
internal enum class Latency { OFF, XELL, REFLEX, ANTILAG }
internal enum class Generation { OFF, XESS, DLSS, FSR }

internal enum class Stage {
    SLEEP, SIMULATION_START, INPUT_SAMPLE, SIMULATION_END,
    SUBMIT_START, SUBMIT_END, PRESENT_START, PRESENT_END,
}

internal interface FrameEvents {
    fun mark(tick: Tick, stage: Stage)
}

internal class Timeline(private val events: FrameEvents? = null) {
    private var next = 0
    private var current: Tick? = null

    fun start(id: Int): Tick {
        check(id == next) { "Expected frame $next, got $id" }
        current?.checkComplete()
        next++
        return Tick(id, events).also { current = it }
    }
}

internal class Tick(val id: Int, private val events: FrameEvents?) {
    val slot: Int = id % IN_FLIGHT
    private var next = 0
    private val times = LongArray(Stage.entries.size)
    val reports = linkedMapOf<String, Any?>()
    var trace: WindowTrace? = null

    fun mark(stage: Stage) {
        check(stage.ordinal == next) { "Frame $id expected ${Stage.entries.getOrNull(next)}, got $stage" }
        times[next++] = System.nanoTime()
        events?.mark(this, stage)
        if (stage == Stage.PRESENT_START) trace?.beforePresent(id)
    }

    fun checkComplete() {
        check(next == Stage.entries.size) { "Frame $id missed ${Stage.entries[next]}" }
    }

    fun measurements(): Map<Stage, Long> {
        checkComplete()
        return Stage.entries.associateWith { times[it.ordinal] }
    }
}

/** Subtract modulo the queue's timestamp width. Neither backend promises a CPU clock epoch. */
internal fun elapsedNs(start: Long, end: Long, nsPerTick: Double, bits: Int = 64): Long {
    require(bits in 1..64 && nsPerTick > 0.0 && nsPerTick.isFinite())
    val mask = ULong.MAX_VALUE shr (64 - bits)
    val ticks = (end - start).toULong() and mask
    return (ticks.toDouble() * nsPerTick).roundToLong().also {
        check(it in 0..30_000_000_000L) { "Implausible GPU interval $it ns" }
    }
}

/** Holds a slot's readbacks until its own queue fence completes. */
internal class Pending(val frame: Frame, val tick: Tick, val collect: () -> Submission)
