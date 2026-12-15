package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.xess.*

internal fun loadIntel(life: Lifetime, evidence: Evidence): XessRuntime {
    val library = evidence.binary("libxess", environment("CAELUM_XESS_SDK").resolve("bin/libxess.dll"))
    val runtime = life.own(XessRuntime.load(library))
    val version = runtime.version()
    evidence.meta("providerVersion", "$version.${version.reserved}")
    return runtime
}

internal fun XessContext.prepare(config: Configuration, evidence: Evidence): Size {
    val (width, height) = config.output
    val quality = XessQuality.valueOf(config.quality.name)
    if (evidence.options.validation) {
        setLoggingCallback(XessLogLevel.DEBUG) { level, message -> evidence.validation("XeSS [$level] $message") }
    }
    evidence.meta("optimalDriver", isOptimalDriver())
    evidence.meta("intelXeFX", intelXeFXVersion())
    evidence.meta("properties-${config.output}", properties(width, height))
    val range = optimalInputResolution(width, height, quality)
    evidence.meta("range-${config.output}-$quality", range)
    val input = range.optimal
    check(input.width in range.minimum.width..range.maximum.width && input.height in range.minimum.height..range.maximum.height)
    val params = when (this) {
        is XessD3D12Context -> {
            initialize(width, height, quality)
            initParams()
        }
        is XessVulkanContext -> {
            initialize(width, height, quality)
            initParams()
        }
    }
    check(params.width == width && params.height == height && params.quality == quality && params.flags == 0)
    setVelocityScale(1f, 1f)
    setJitterScale(1f, 1f)
    check(velocityScale() == XessScale(1f, 1f) && jitterScale() == XessScale(1f, 1f))
    return Size(input.width, input.height)
}

internal fun intelD3D12(dx: DirectRenderer, life: Lifetime): D3DProvider {
    val runtime = loadIntel(life, dx.evidence)
    return D3DProvider { scope, config ->
        val context = scope.own(runtime.createD3D12Context(dx.device))
        object : D3DEffect {
            override val input = context.prepare(config, dx.evidence)
            override val label = "XeSS ${runtime.version()}"
            override fun bind(textures: DirectImages) = DirectDispatch { _, list, frame ->
                context.execute(
                    list, textures.color.resource, textures.motion.resource, textures.depth.resource, textures.output.resource,
                    input.width, input.height, frame.jitter.x, frame.jitter.y, frame.reset,
                ).toString()
            }
        }
    }
}
