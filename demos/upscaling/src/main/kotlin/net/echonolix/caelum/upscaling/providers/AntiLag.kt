package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.fsr.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.vulkan.VulkanDevice
import java.nio.file.Path

internal fun antiLag(life: Lifetime, dx: DirectRenderer): FrameEvents {
    val bridge = System.getenv("CAELUM_ANTILAG_BRIDGE")?.let(Path::of)
        ?: Path.of("fsr/build/antilag/caelum_antilag2.dll")
    val api = try {
        FsrAntiLagD3D12.open(dx.evidence.binary("antiLag", bridge), dx.device)
    } catch (e: FsrAntiLagException) {
        if (e.hresult != 0x80070006.toInt()) throw e
        throw Unsupported("Anti-Lag 2 driver unavailable, ${e.message}").apply { initCause(e) }
    }
    life.defer {
        api.close()
        dx.evidence.meta("antiLagRemainingReferences", api.remainingReferences)
    }
    return object : FrameEvents {
        override fun mark(tick: Tick, stage: Stage) {
            val enabled = dx.options.featuresEnabled(tick.id)
            if (stage == Stage.SLEEP) {
                tick.reports["antiLag"] = enabled
                tick.reports["update"] = api.update(tick.id.toLong(), enabled, if (dx.options.trace) TRACE_FPS.toUInt() else 0u)
            }
            if (stage == Stage.PRESENT_START && dx.options.generation == Generation.FSR && enabled) {
                tick.reports["endOfRendering"] = api.markEndOfFrameRendering(tick.id.toLong(), dx.swapchain)
            }
        }
    }.also { life.defer { api.detachSwapchain() } }
}

internal fun antiLag(life: Lifetime, vk: VulkanDevice): FrameEvents {
    val api = life.own(FsrAntiLagVulkan.open(vk.device, extensionEnabled = true, featureEnabled = true))
    return object : FrameEvents {
        override fun mark(tick: Tick, stage: Stage) {
            if (stage == Stage.SLEEP) {
                val enabled = vk.options.featuresEnabled(tick.id)
                api.input(tick.id.toLong(), enabled, if (vk.options.trace) TRACE_FPS.toUInt() else 0u)
                tick.reports["antiLag"] = enabled
                tick.reports["inputId"] = tick.id
            }
            if (stage == Stage.PRESENT_START) {
                api.present(tick.id.toLong())
                tick.reports["presentId"] = tick.id
            }
        }
    }
}
