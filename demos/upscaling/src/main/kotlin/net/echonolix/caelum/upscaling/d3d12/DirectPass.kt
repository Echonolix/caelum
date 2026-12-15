package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.upscaling.providers.*
import net.echonolix.caelum.fsr.FsrResources
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.JAVA_FLOAT

internal fun interface D3DProvider {
    fun configure(life: Lifetime, config: Configuration): D3DEffect
}

internal fun interface DirectDispatch {
    fun record(arena: Arena, list: Com, frame: Frame): String
}

internal interface D3DEffect {
    val input: Size
    val label: String
    fun sample(frame: Int, output: Size): Jitter = Scene.halton(frame, input, output)
    fun bind(textures: DirectImages): DirectDispatch
}

internal fun d3dProvider(renderer: DirectRenderer, life: Lifetime): D3DProvider? = when (renderer.options.mode) {
    Mode.NATIVE, Mode.BILINEAR -> null
    Mode.XESS -> intelD3D12(renderer, life)
    Mode.DLSS -> renderer.sl?.superResolutionD3D12() ?: nvidiaD3D12(renderer, life)
    Mode.FSR -> amdD3D12(renderer, life)
}

internal class DirectImages(life: Lifetime, device: Com, input: Size, outputSize: Size, options: Options) {
    private val trace = options.ray != RayMode.OFF
    private val flags = if (trace) 4 else 1
    val color = life.texture(device, input, DX_RGBA16F, Pixels.HDR, flags)
    val motion = life.texture(device, input, DX_RG16F, Pixels.MOTION, flags)
    val depth = if (trace) life.texture(device, input, DX_R32F, Pixels.DEPTH, 4)
        else life.texture(device, input, DX_R32_TYPELESS, Pixels.DEPTH, 2)
    val rays = if (trace) RayLayers(
        life.texture(device, input, DX_RGBA16F, Pixels.HDR, 4),
        life.texture(device, input, DX_RGBA16F, Pixels.HDR, 4),
        life.texture(device, input, DX_RGBA16F, Pixels.HDR, 4),
        life.texture(device, input, DX_R32F, Pixels.DEPTH, 4),
        life.texture(device, outputSize, DX_RGBA16F, Pixels.HDR, 4),
    ) else null
    val exposure = life.texture(device, Size(1, 1), DX_R32F, Pixels.DEPTH, 1)
    val output = life.texture(device, outputSize, DX_RGBA16F, Pixels.HDR, 1 or 4)
    val opaque = if (options.mask == ReactiveMask.SDK) life.texture(device, input, DX_RGBA16F, Pixels.HDR, 1) else null
    val materialMask = if (options.mask == ReactiveMask.MATERIAL) life.texture(device, input, DX_R8_UNORM, Pixels.MASK, 1) else null
    val mask = if (opaque != null) life.texture(device, input, DX_R8_UNORM, Pixels.MASK, 4) else materialMask
}

internal class DirectLayers(life: Lifetime, device: Com, size: Size) {
    val scene = life.texture(device, size, DX_RGBA8, Pixels.RGBA, 1)
    val ui = life.texture(device, size, DX_RGBA8, Pixels.RGBA, 1)
}

internal class DirectPass(
    life: Lifetime,
    private val dx: DirectRenderer,
    private val config: Configuration,
    override val input: Size,
    private val effect: D3DEffect?,
) : Pass {
    private val device = dx.device
    private val list = dx.list
    private val images = DirectImages(life, device, input, config.output, dx.options)
    private val rays = if (images.rays != null) DirectRays(life, dx, images) else null
    private val dispatch = effect?.bind(images)
    private val targets = listOf(images.color, images.motion, images.depth, images.output)
    private val buffers = List(2) { index ->
        val com = life.own(life.arena.create("ID3D12Resource") { iid, out ->
            dx.swapchain.call("GetBuffer", index, iid, out) as Int
        })
        Texture(com, config.output, Pixels.RGBA, 0)
    }
    private val layers = if (dx.options.separateUi) DirectLayers(life, device, config.output) else null
    private val nvidia = if (dx.options.generation == Generation.DLSS) {
        NvidiaFrames(checkNotNull(dx.sl)).d3d12(images, checkNotNull(layers))
    } else null
    private val amd = dx.amdProxy?.let {
        AmdFrames(life, it, input, config.output, FsrResources.surfaceFormatDX12(DX_RGBA8), dx.evidence)
            .apply { bind(images, checkNotNull(layers)) }
    }
    // The scene MRTs need adjacent slots. The SDK mask pass also renders an opaque-only pair.
    private val colors = listOf(
        images.color, images.motion, images.materialMask, images.output, images.exposure,
        buffers[0], buffers[1], images.opaque, images.opaque?.let { images.motion }, layers?.scene, layers?.ui,
    )
    private val rtvs = DescriptorHeap(life, device, 2, colors.size)
    private val dsv = DescriptorHeap(life, device, 3, 1).cpu(0)
    private val views = DescriptorHeap(life, device, 0, 4)
    private val rtv = List(colors.size) { rtvs.cpu(it) }
    private val srv = List(4) { views.gpu(it) }
    private val pipelines = Pipelines(life, device, images.materialMask != null)
    private val additional = listOfNotNull(images.mask, rays?.original) + images.rays?.bindings.orEmpty()
    private val readbacks = List(IN_FLIGHT) {
        if (dx.options.capture) (targets + buffers + additional).associateWith { Readback(life, device, it) }
        else emptyMap()
    }

    init {
        val arena = life.arena
        for ((i, texture) in colors.withIndex()) {
            if (texture == null || rays != null && i < 2) continue
            device.call("CreateRenderTargetView", texture.resource.segment, NULL, rtv[i])
        }
        if (rays == null) {
            val description = arena.record("D3D12_DEPTH_STENCIL_VIEW_DESC") {
                i("Format", DX_D32)
                i("ViewDimension", 3)
            }
            device.call("CreateDepthStencilView", images.depth.resource.segment, description.memory, dsv)
        }
        for ((i, texture) in targets.withIndex()) {
            val view = if (texture == images.depth) {
                arena.record("D3D12_SHADER_RESOURCE_VIEW_DESC") {
                    i("Format", DX_R32F)
                    i("ViewDimension", 4)
                    i("Shader4ComponentMapping", 5768)
                    child("Texture2D", "D3D12_TEX2D_SRV").i("MipLevels", 1)
                }.memory
            } else NULL
            device.call("CreateShaderResourceView", texture.resource.segment, view, views.cpu(i))
        }
    }

    override fun sample(frame: Int): Jitter = effect?.sample(frame, config.output) ?: Jitter(0f, 0f)

    override fun draw(frame: Frame, tick: Tick): Pending = Arena.ofConfined().use { arena ->
        val copies = readbacks[tick.slot]
        val index = dx.swapchain.call("GetCurrentBackBufferIndex") as Int
        val back = buffers[index]
        dx.begin(tick)
        val scene = if (rays != null) rays.record(arena, frame, tick.slot) else {
            images.color.transition(arena, list, DX_RENDER)
            images.motion.transition(arena, list, DX_RENDER)
            images.depth.transition(arena, list, DX_DEPTH)
            if (images.opaque != null) {
                images.opaque.transition(arena, list, DX_RENDER)
                pipelines.draw(list, arena, frame.copy(reactive = false), input, rtv[7], dsv)
                images.opaque.transition(arena, list, DX_READ)
            }
            images.materialMask?.transition(arena, list, DX_RENDER)
            pipelines.draw(list, arena, frame, input, rtv[0], dsv)
            images.materialMask?.transition(arena, list, DX_READ)
            "control"
        }
        val status = if (dispatch != null) {
            images.exposure.transition(arena, list, DX_RENDER)
            list.call("ClearRenderTargetView", rtv[4], arena.allocateFrom(JAVA_FLOAT, 1f, 1f, 1f, 1f), 0, NULL)
            if (frame.capture) {
                images.output.transition(arena, list, DX_RENDER)
                val clear = Scene.SENTINEL
                list.call("ClearRenderTargetView", rtv[3], arena.allocateFrom(JAVA_FLOAT, clear, clear, clear, clear), 0, NULL)
            }
            images.color.transition(arena, list, DX_READ)
            images.depth.transition(arena, list, DX_READ)
            images.motion.transition(arena, list, DX_READ)
            images.exposure.transition(arena, list, DX_READ)
            images.output.transition(arena, list, DX_UAV)
            val result = dispatch.record(arena, list, frame)
            // Invalidate the provider’s compute/graphics roots before changing its resource bindings.
            list.call("ClearState", NULL)
            images.output.uavBarrier(arena, list)
            if (rays != null) "$scene + $result" else result
        } else scene
        val output = if (effect == null) images.color else images.output
        if (frame.capture) {
            for (texture in additional) copies.getValue(texture).recordCopy(arena, list)
            for (texture in targets) {
                if (texture != images.output || effect != null) copies.getValue(texture).recordCopy(arena, list)
            }
        }
        val source = when (frame.view) {
            View.OUTPUT -> output
            View.COLOR -> images.color
            View.MOTION -> images.motion
            View.DEPTH -> images.depth
        }
        source.transition(arena, list, DX_PIXEL)
        fun display(target: Texture, descriptor: Int, layer: Int) {
            target.transition(arena, list, DX_RENDER)
            pipelines.draw(list, arena, frame, config.output, rtv[descriptor],
                views = views, source = srv[targets.indexOf(source)], directOutput = source == images.output, layer = layer)
        }
        if (layers != null) {
            display(layers.scene, 9, 0)
            display(layers.ui, 10, 1)
            layers.scene.transition(arena, list, DX_READ)
            layers.ui.transition(arena, list, DX_READ)
        }
        display(back, 5 + index, if (frame.paused || layers != null && dx.options.generation != Generation.FSR) 2 else 0)
        if (frame.capture) copies.getValue(back).recordCopy(arena, list)
        back.transition(arena, list, 0)
        if (layers != null) {
            images.depth.transition(arena, list, DX_READ)
            images.motion.transition(arena, list, DX_READ)
            nvidia?.invoke(frame, list)
            dx.intelFrames?.tag(tick, frame, images, layers)
            amd?.record(list, frame, tick)
        }
        val (fence, present) = dx.submit(tick)
        amd?.presented(tick)
        Pending(frame, tick) {
            Arena.ofConfined().use { scope ->
                val duration = dx.collect(scope, tick, fence)
                fun read(image: Texture): Image = copies.getValue(image).read(scope)
                val result = if (frame.capture) Capture(
                    read(images.color), read(images.motion), read(images.depth),
                    if (effect == null) null else read(output), read(back), images.mask?.let { read(it) },
                    images.rays?.map(::read), rays?.original?.let(::read),
                ) else null
                Submission(status, fence, present, output.resource.address, source.resource.address, result, duration)
            }
        }
    }
}
