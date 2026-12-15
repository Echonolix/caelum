package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.fsr.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*

internal fun loadAmd(life: Lifetime, evidence: Evidence): FsrRuntime {
    val api = if (evidence.options.backend == Backend.D3D12) "dx12" else "vk"
    val path = environment("CAELUM_FSR_SDK").resolve("Kits/FidelityFX/signedbin")
    val loader = evidence.binary("loader", path.resolve("amd_fidelityfx_loader_$api.dll"))
    evidence.binary("upscaler", path.resolve("amd_fidelityfx_upscaler_$api.dll"))
    return life.own(FsrRuntime.load(loader))
}

internal fun Size.extent(): FsrExtent = FsrExtent(width, height)

internal class Upscale<C : FsrContext>(
    life: Lifetime,
    backend: FsrBackend<C>,
    config: Configuration,
    evidence: Evidence,
) {
    private val display = config.output.extent()
    private val quality = FsrQuality.valueOf(config.quality.name)
    private val versions = backend.versions()
    private val selected = evidence.options.fsrVersion?.let { name ->
        versions.singleOrNull { it.name == name } ?: throw Unsupported("No FSR provider $name in $versions")
    }
    private val render = backend.renderSize(display, quality, selected?.id)
    val input = Size(render.width, render.height)
    val context: C
    private val phases: Int

    init {
        evidence.meta("availableProviders", versions)
        val debug = evidence.options.validation
        context = life.own(backend.create(render, display, flags = if (debug) 129u else 1u, versionId = selected?.id,
            onMessage = if (debug) FsrMessageCallback { level, text -> evidence.validation("FSR [$level] $text") } else null))
        evidence.meta("providerVersion", context.providerVersion)
        evidence.meta("reactiveSource", evidence.options.mask)
        check(context.renderSize(display, quality) == render)
        val needs = context.resourceRequirements()
        evidence.meta("requirements", needs)
        if ((needs.requiresReactive && !evidence.options.reactive) || needs.requiresTransparencyAndComposition) {
            throw Unsupported("Provider requires additional mask resources $needs")
        }
        phases = context.jitterPhaseCount(input.width, display.width)
        check(phases > 0)
        evidence.meta("phaseCount-${config.output}-$quality", phases)
    }

    fun sample(frame: Int): Jitter {
        val jitter = context.jitterOffset(frame % phases, phases)
        return Jitter(jitter.x, jitter.y)
    }

    fun parameters(
        frame: Frame, color: FsrResource, depth: FsrResource, motion: FsrResource,
        output: FsrResource, exposure: FsrResource, reactive: FsrResource? = null,
    ): FsrFrame = FsrFrame(
        color, depth, motion, output, render, display, FsrJitter(frame.jitter.x, frame.jitter.y),
        Scene.FRAME_MS, Scene.NEAR, Scene.FAR, Scene.FOV, frame.reset, exposure, reactive,
    )
}

internal fun amdD3D12(dx: DirectRenderer, life: Lifetime): D3DProvider {
    val backend = loadAmd(life, dx.evidence).d3d12(dx.device)
    return D3DProvider { scope, config ->
        val upscaler = Upscale(scope, backend, config, dx.evidence)
        val context = upscaler.context
        object : D3DEffect {
            override val input = upscaler.input
            override val label = "FSR ${context.providerVersion.name}"
            override fun sample(frame: Int, output: Size): Jitter = upscaler.sample(frame)

            override fun bind(textures: DirectImages): DirectDispatch {
                val color = context.image(textures.color.resource)
                val depth = context.image(textures.depth.resource)
                val motion = context.image(textures.motion.resource)
                val output = context.image(textures.output.resource, state = 2u)
                val exposure = context.image(textures.exposure.resource)
                val mask = textures.mask
                val generate = textures.opaque?.let {
                    FsrReactiveMask(context.image(it.resource), color,
                        context.image(checkNotNull(mask).resource, state = 2u), input.extent(), 1f, 0.1f, 0.9f, 8u)
                }
                val reactive = generate?.outReactive?.withState(4u) ?: textures.materialMask?.let { context.image(it.resource) }
                return DirectDispatch { arena, list, frame ->
                    if (mask != null && generate != null) {
                        mask.transition(arena, list, DX_UAV)
                        context.generateReactiveMask(list, generate)
                        mask.uavBarrier(arena, list)
                        mask.transition(arena, list, DX_READ)
                    }
                    context.dispatch(list, upscaler.parameters(frame, color, depth, motion, output, exposure, reactive))
                    "0"
                }
            }
        }
    }
}
