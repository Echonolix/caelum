package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.dlss.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories

internal class Ngx(life: Lifetime, private val evidence: Evidence) {
    private val bridge = System.getenv("CAELUM_DLSS_BRIDGE")?.let(Path::of)
        ?: Path.of("dlss/build/native/windows-x86_64/caelum_dlss_ngx.dll")
    val reconstruct = evidence.options.ray == RayMode.DLSSD
    val rrOptions = DlssdCreateOptions(packedRoughness = true, preset = evidence.options.rayPreset)
    val label = if (reconstruct) "NGX DLSSD" else "NGX DLSS SR"
    private val kind = if (reconstruct) DlssFeatureKind.RAY_RECONSTRUCTION else DlssFeatureKind.SUPER_RESOLUTION
    private val library = environment("CAELUM_DLSS_SDK").resolve("lib/Windows_x86_64/rel").resolve(kind.dllName)
    val runtime = life.own(DlssRuntime.load(evidence.binary("bridge", bridge)))
    val project = DlssProject(
        UUID.fromString("26c8f002-667e-411d-b1dc-b764ca86a333"), "Caelum-1.0",
        evidence.directory.resolve("ngx").createDirectories(), evidence.binary(kind.dllName.removeSuffix(".dll"), library),
        feature = kind,
    )

    fun checkSupport(requirements: DlssRequirements) {
        evidence.meta("bridgeAbi", runtime.raw.abiVersion)
        evidence.meta("requirements", requirements)
        if (!requirements.supported) throw Unsupported("NGX requirements $requirements")
    }

    fun checkInit(session: DlssSession) {
        evidence.meta("initResult", session.initResult)
        if (reconstruct) evidence.meta("requestedRayPreset", rrOptions.preset)
        evidence.meta("capabilities", session.capabilities)
        evidence.meta("providerVersion", "$label (runtime model unknown)")
        if (!session.capabilities.available) throw Unsupported("DLSS unavailable ${session.capabilities}")
    }

    fun settings(session: DlssSession, config: Configuration): DlssSettings {
        val quality = DlssQuality.valueOf(config.quality.name)
        val result = session.optimalSettings(config.output.width, config.output.height, quality)
        evidence.meta("range-${config.output}-$quality", mapOf(
            "minimum" to listOf(result.minWidth, result.minHeight),
            "optimal" to listOf(result.renderWidth, result.renderHeight),
            "maximum" to listOf(result.maxWidth, result.maxHeight),
        ))
        return result
    }
}

internal val dlssFrame = DlssFrameOptions(frameTimeMs = Scene.FRAME_MS)

internal fun nvidiaD3D12(dx: DirectRenderer, life: Lifetime): D3DProvider {
    val ngx = Ngx(life, dx.evidence)
    ngx.checkSupport(ngx.runtime.d3d12Requirements(ngx.project, dx.adapter))
    val session = life.own(ngx.runtime.createD3D12Session(ngx.project, dx.device))
    ngx.checkInit(session)
    return D3DProvider { scope, config ->
        val settings = ngx.settings(session, config)
        dx.begin()
        val feature = if (ngx.reconstruct) scope.own(session.createRayReconstructionFeature(
            dx.list, settings, ngx.rrOptions,
        )) else scope.own(session.createFeature(dx.list, settings))
        dx.submit()
        dx.evidence.meta("create-${config.output}-${config.quality}", feature.createResult)
        object : D3DEffect {
            override val input = Size(settings.renderWidth, settings.renderHeight)
            override val label = ngx.label
            override fun bind(textures: DirectImages): DirectDispatch {
                if (feature is DlssdD3D12Feature) {
                    val rays = checkNotNull(textures.rays)
                    return DirectDispatch { _, list, frame ->
                        val camera = Camera(frame)
                        feature.evaluate(
                            list, textures.color.resource, textures.depth.resource, textures.motion.resource,
                            textures.output.resource, rays.diffuse.resource, rays.specular.resource, rays.normals.resource,
                            null, camera.view, camera.projection, frame.jitter.x, frame.jitter.y, frame.reset,
                            specularHitDistance = rays.distance.resource, exposure = textures.exposure.resource,
                            options = dlssFrame,
                        ).toString()
                    }
                }
                check(feature is DlssD3D12Feature)
                return DirectDispatch { _, list, frame ->
                    feature.evaluate(
                        list, textures.color.resource, textures.depth.resource, textures.motion.resource, textures.output.resource,
                        frame.jitter.x, frame.jitter.y, frame.reset, exposure = textures.exposure.resource, options = dlssFrame,
                    ).toString()
                }
            }
        }
    }
}
