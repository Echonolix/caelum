package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.Backend

/** SDK counters are diagnostic. Only an independent compositor trace can prove
 * that an application frame and an intermediate position were both visible. */
internal class GenerationChecks(private val options: Options) {
    private var enabled = 0
    private var disabled = 0
    private var foreground = 0
    private var requested = 0L
    private var callbacks = 0L
    private var replacements = 0uL
    private val counts = sortedMapOf<Int, Int>()
    private val stable = sortedMapOf<Int, Int>()
    private var lastObserved = -1

    fun record(tick: Tick) {
        check(tick.id == lastObserved + 1)
        lastObserved = tick.id
        val active = options.featuresEnabled(tick.id)
        check(tick.reports["enabled"] == active) { "Frame ${tick.id} did not apply the requested generation state $active" }
        if (active) enabled++ else disabled++
        if (options.generation == Generation.FSR) return
        val n = tick.reports["presented"] as Int
        check(n >= 0) { "Invalid presented count $n" }
        if (options.generation == Generation.XESS) {
            check(tick.reports["setPresentId"] == 0 && (tick.reports["lastPresentStatus"] as Int) >= 0)
            if (!active) check(n <= 1) { "Disabled XeSS-FG reported $n frames" }
            check(n <= options.interpolated + 1) { "XeSS-FG reported more frames than configured" }
        }
        if (!active) return
        if (tick.reports["windowFocused"] == true) foreground++
        counts[n] = counts.getOrDefault(n, 0) + 1
        if (tick.id in TRACE_START..144) stable[n] = stable.getOrDefault(n, 0) + 1
    }

    /** AMD callbacks may finish after the last frame. Collect after waitForPresents,
     * before the corresponding FG context or replacement swapchain is destroyed. */
    fun amd(dispatchCount: Long, generated: Long, replacementPresentCount: ULong?) {
        check(dispatchCount >= 0 && generated >= 0)
        callbacks += dispatchCount
        requested += generated
        replacements += replacementPresentCount ?: 0uL
    }

    fun focusDiagnostic(): String = if (options.generation == Generation.DLSS && foreground < enabled)
        ". DLSS-G needs a foreground window ($foreground/$enabled enabled submissions in foreground)" else ""

    fun report(): Map<String, Any?> {
        val amd = options.generation == Generation.FSR
        val vkAmd = amd && options.backend == Backend.VULKAN
        val reported = if (amd) callbacks > 0 && requested > 0 &&
            (!vkAmd || replacements > (enabled + disabled).toULong())
        else counts.keys.any { it > 1 }
        return mapOf(
            "mode" to options.generation, "enabledSubmissions" to enabled, "disabledSubmissions" to disabled,
            "foregroundWhileEnabled" to foreground.takeIf { options.generation == Generation.DLSS },
            "sdkPresentedHistogram" to counts.takeUnless { amd },
            "sdkPresented104to144" to stable.takeUnless { amd },
            "sdkPresentedWhileEnabled" to if (amd) null else counts.entries.sumOf { it.key.toLong() * it.value },
            "fgCallbacks" to callbacks.takeIf { amd }, "requestedFrames" to requested.takeIf { amd },
            "replacementPresents" to replacements.takeIf { vkAmd }, "sdkActivity" to reported,
        )
    }

    fun verify(tracePassed: Boolean) {
        val amd = options.generation == Generation.FSR
        if (amd) {
            check(callbacks == enabled.toLong()) { "$callbacks FG callbacks for $enabled enabled submissions" }
            check(requested in 0..callbacks) { "Unexpected number of requested frames $requested" }
            if (options.backend == Backend.VULKAN) {
                val submitted = (enabled + disabled).toULong()
                check(replacements in submitted..(submitted + requested.toULong())) {
                    "$replacements replacement presents for $submitted submissions and $requested generated frames"
                }
            }
        }
        if (enabled < 16) return
        check(report()["sdkActivity"] == true) { "No SDK generation activity across $enabled enabled submissions" + focusDiagnostic() }
        if (options.trace) {
            check(tracePassed) { "Missing independent presentation trace" }
            if (!amd) {
                // DLSS-G reports counts since the previous query, not a cumulative frame counter.
                val observed = if (options.dynamicTarget != 0) stable.keys.any { it > 1 }
                    else options.interpolated + 1 in stable
                check(observed) { "SDK did not confirm the requested generation mode during the measured interval $stable" +
                    focusDiagnostic() }
            }
        }
    }
}
