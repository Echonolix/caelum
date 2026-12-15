package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import kotlin.test.*

class TimelineTest {
    @Test fun incompleteDuplicateAndCrossedMarkersFail() {
        val timeline = Timeline()
        val first = timeline.start(0)
        assertFailsWith<IllegalStateException> { first.mark(Stage.PRESENT_END) }
        first.mark(Stage.SLEEP)
        assertFailsWith<IllegalStateException> { timeline.start(1) }
        assertFailsWith<IllegalStateException> { first.mark(Stage.SLEEP) }
        for (stage in Stage.entries.drop(1)) first.mark(stage)
        assertEquals(Stage.entries, first.measurements().keys.toList())
        assertFailsWith<IllegalStateException> { timeline.start(0) }
        assertFailsWith<IllegalStateException> { timeline.start(2) }
        assertEquals(1, timeline.start(1).id)
    }

    @Test fun timestampWrapUsesTheQueueWidth() {
        assertEquals(10L, elapsedNs(0xffff_fffeL, 3, 2.0, 32))
        assertEquals(3L, elapsedNs(-2L, 1, 1.0))
        assertFailsWith<IllegalArgumentException> { elapsedNs(0, 1, 1.0, 0) }
        assertFailsWith<IllegalStateException> { elapsedNs(50, 49, 1.0) }
    }

    @Test fun frameGenerationRequiresItsCompatibleLatencyOwner() {
        val base = Options(Backend.D3D12, Mode.NATIVE, true, 4, Size(1280, 720), Quality.QUALITY,
            null, null, false, View.OUTPUT, false, 1, ReactiveMask.OFF, null)
        assertFailsWith<IllegalArgumentException> { base.copy(generation = Generation.XESS) }
        assertFailsWith<IllegalArgumentException> { base.copy(generation = Generation.DLSS, latency = Latency.XELL) }
        assertFailsWith<IllegalArgumentException> { base.copy(backend = Backend.VULKAN, latency = Latency.XELL) }
        base.copy(generation = Generation.XESS, latency = Latency.XELL)
        base.copy(generation = Generation.DLSS, latency = Latency.REFLEX)
    }
}
