package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import kotlin.test.*

class GenerationChecksTest {
    private val base = Options(
        Backend.D3D12, Mode.NATIVE, false, TRACE_END, Size(1920, 1080), Quality.QUALITY,
        null, null, true, View.OUTPUT, false, 1, ReactiveMask.OFF, null, generation = Generation.FSR,
    )

    private fun record(options: Options, focused: Boolean = true, count: (Int) -> Int): GenerationChecks {
        val checks = GenerationChecks(options)
        repeat(checkNotNull(options.frames)) { id ->
            val tick = Tick(id, null)
            tick.reports["enabled"] = options.featuresEnabled(id)
            if (options.generation == Generation.DLSS) tick.reports["windowFocused"] = focused
            tick.reports["presented"] = count(id)
            tick.reports["setPresentId"] = 0
            tick.reports["lastPresentStatus"] = 0
            checks.record(tick)
        }
        return checks
    }

    @Test fun asynchronousCountsMustMatchSubmittedWork() {
        val options = base.copy(backend = Backend.VULKAN, toggle = true)
        fun run(callbacks: Long, requested: Long, presents: ULong) {
            val check = record(options) { 1 }
            check.amd(callbacks, requested, presents)
            check.verify(false)
        }
        run(114, 114, 274u)
        assertFailsWith<IllegalStateException> { run(113, 113, 273u) }
        assertFailsWith<IllegalStateException> { run(114, 115, 275u) }
        assertFailsWith<IllegalStateException> { run(114, 114, 160u) }
        assertFailsWith<IllegalStateException> { run(114, 114, 275u) }
        assertFailsWith<IllegalStateException> { run(114, 0, 160u) }
    }

    @Test fun fixedGenerationNeedsMatchingSdkCountsAndAnIndependentTrace() {
        val options = base.copy(generation = Generation.DLSS, latency = Latency.REFLEX, trace = true, interpolated = 2)
        val run = record(options) { 3 }
        run.verify(true)
        assertFailsWith<IllegalStateException> { run.verify(false) }
        assertFailsWith<IllegalStateException> { record(options) { 1 }.verify(true) }
        assertFailsWith<IllegalStateException> { record(options) { 2 }.verify(true) }
        assertFailsWith<IllegalStateException> { record(options) { if (it < 104) 3 else 1 }.verify(true) }
        val dynamic = options.copy(dynamicTarget = 120, interpolated = 1)
        record(dynamic) { if (it % 4 == 0) 3 else 1 }.verify(true)
    }

    @Test fun backgroundDlssDoesNotCountSdkSuccessAsInterpolation() {
        val options = base.copy(generation = Generation.DLSS, latency = Latency.REFLEX, toggle = true)
        val checks = record(options, focused = false) { 1 }
        assertEquals(0, checks.report()["foregroundWhileEnabled"])
        val error = assertFailsWith<IllegalStateException> { checks.verify(false) }
        assertContains(error.message.orEmpty(), "0/114 enabled submissions in foreground")
        val focused = record(options) { 1 }
        assertEquals(114, focused.report()["foregroundWhileEnabled"])
        assertEquals("", focused.focusDiagnostic())
        assertFailsWith<IllegalStateException> { focused.verify(false) }
    }

    @Test fun intelChecksDisabledFramesAndConfiguredLimit() {
        val options = base.copy(generation = Generation.XESS, latency = Latency.XELL, toggle = true)
        record(options) { if (options.featuresEnabled(it)) 2 else 1 }.verify(false)
        assertFailsWith<IllegalStateException> { record(options) { 2 } }
        assertFailsWith<IllegalStateException> { record(options.copy(toggle = false)) { 3 } }
        val checks = GenerationChecks(options)
        assertFailsWith<IllegalStateException> { checks.record(Tick(1, null)) }
        val tick = Tick(0, null)
        tick.reports["enabled"] = true
        assertFailsWith<IllegalStateException> { checks.record(tick) }
    }

    @Test fun pausedMenuFreezesObjectAndCameraUntilTheCut() {
        fun frame(id: Int) = Frame(id, Configuration(base.initial, base.quality), Size(1280, 720),
            Jitter(0f, 0f), View.OUTPUT, false, hud = true, paused = id in 56..63)
        val last = frame(55)
        for (id in 56..63) {
            val menu = frame(id)
            assertEquals(last.boxAt(55), menu.boxAt(id))
            assertEquals(last.cameraAt(55), menu.cameraAt(id))
            assertEquals(menu.boxAt(id), menu.boxAt(menu.previous))
            assertEquals(menu.cameraAt(id), menu.cameraAt(menu.previous))
            assertEquals(3f, menu.constants(false, 2)[18])
        }
        val cut = frame(64)
        assertTrue(cut.reset)
        assertNotEquals(last.cameraAt(55), cut.cameraAt(64))
    }
}
