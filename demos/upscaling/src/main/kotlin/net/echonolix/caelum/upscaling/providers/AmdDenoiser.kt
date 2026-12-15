package net.echonolix.caelum.upscaling.providers

import net.echonolix.caelum.fsr.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.d3d12.*
import net.echonolix.caelum.upscaling.scene.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment.NULL

/** DX12 Ray Regeneration operates on the unmodulated reflection signal alone. */
internal class AmdDenoiser(life: Lifetime, dx: DirectRenderer, private val images: DirectImages) {
    private val render = images.color.size
    private val layers = checkNotNull(images.rays)
    private val context: FsrDenoiserContext

    init {
        val path = environment("CAELUM_FSR_SDK").resolve("Kits/FidelityFX/signedbin")
        val loader = dx.evidence.binary("denoiserLoader", path.resolve("amd_fidelityfx_loader_dx12.dll"))
        dx.evidence.binary("denoiser", path.resolve("amd_fidelityfx_denoiser_dx12.dll"))
        val backend = life.own(FsrDenoiser.load(loader)).d3d12(dx.device)
        val providers = try {
            backend.versions()
        } catch (error: FsrException) {
            if (error.code != 4u) throw error
            throw Unsupported("Ray Regeneration reported no provider on this adapter").apply { initCause(error) }
        }
        dx.evidence.meta("denoiserProviders", providers)
        if (providers.isEmpty()) throw Unsupported("No FSR Ray Regeneration provider on this adapter")
        context = life.own(backend.createIndirectSpecular(render.extent(), if (dx.options.validation) 2u else 0u))
        dx.evidence.meta("denoiserProvider", context.providerVersion)
    }

    private val indirect = life.texture(dx.device, render, DX_RGBA16F, Pixels.HDR, 4)
    private val linearDepth = life.texture(dx.device, render, DX_R32F, Pixels.DEPTH, 4)
    private val motion3D = life.texture(dx.device, render, DX_RGBA16F, Pixels.HDR, 4)
    private val direct = life.texture(dx.device, render, DX_RGBA16F, Pixels.HDR, 4)
    private val filtered = life.texture(dx.device, render, DX_RGBA16F, Pixels.HDR, 4)
    val original = life.texture(dx.device, render, DX_RGBA16F, Pixels.HDR, 4)
    val targets = listOf(indirect, linearDepth, motion3D, direct, filtered, original)
    private val inputs = listOf(indirect, linearDepth, motion3D, layers.normals, layers.specular, layers.diffuse)
    private val resources = inputs.associateWith { context.image(it.resource) }
    private val output = context.image(filtered.resource, state = 2u)

    fun record(arena: Arena, list: Com, frame: Frame) {
        for (image in inputs) image.transition(arena, list, DX_READ)
        val camera = Camera(frame)
        context.dispatch(list, FsrDenoiserFrame(
            frame.id.toUInt(), render.extent(), resources.getValue(indirect), output,
            resources.getValue(linearDepth), resources.getValue(motion3D), resources.getValue(layers.normals),
            resources.getValue(layers.specular), resources.getValue(layers.diffuse), camera.view, camera.projection,
            Scene.NEAR, Scene.FAR, FsrJitter(frame.jitter.x, frame.jitter.y),
            FsrVec3(frame.cameraAt(frame.previous) - frame.cameraAt(frame.id), 0f, 0f), reset = frame.reset,
        ))
        list.call("ClearState", NULL)
        filtered.uavBarrier(arena, list)
        direct.uavBarrier(arena, list)
        images.color.uavBarrier(arena, list)
        layers.specular.transition(arena, list, DX_UAV)
    }
}
