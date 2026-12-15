package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.providers.AmdDenoiser
import net.echonolix.caelum.upscaling.scene.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*

internal class DirectRays(life: Lifetime, dx: DirectRenderer, private val images: DirectImages) {
    private val device = dx.device
    private val list = dx.list
    private val world = DirectWorld(life, dx)
    private val samples = dx.options.referenceSamples
    private val layers = checkNotNull(images.rays)
    private val amd = if (dx.options.ray == RayMode.FSR) AmdDenoiser(life, dx, images) else null
    val original get() = amd?.original
    private val targets = listOf(images.color, images.motion, images.depth) + layers.bindings + amd?.targets.orEmpty()
    private val descriptors = DescriptorHeap(life, device, 0, targets.size)
    private val table = descriptors.gpu(0)
    private val heaps = life.arena.allocateFrom(ADDRESS, descriptors.heap.segment)
    private val root = life.own(rootSignature())
    private val rays = life.own(pipeline(if (amd == null) "RayCS" else "IndirectCS"))
    private val reference = if (dx.options.capture) life.own(pipeline("ReferenceCS")) else null
    private val compose = if (amd != null) life.own(pipeline("ComposeCS")) else null

    init {
        for ((i, texture) in targets.withIndex()) {
            device.call("CreateUnorderedAccessView", texture.resource.segment, NULL, NULL, descriptors.cpu(i))
        }
    }

    private fun rootSignature(): Com = Arena.ofConfined().use { arena ->
        val range = arena.record("D3D12_DESCRIPTOR_RANGE") {
            i("RangeType", 1) // UAV
            i("NumDescriptors", targets.size)
        }
        val params = arena.record("D3D12_ROOT_PARAMETER", 3)
        params[0].apply {
            i("ParameterType", 1)
            child("Constants", "D3D12_ROOT_CONSTANTS").i("Num32BitValues", RayScene.CONSTANT_BYTES / 4)
        }
        params[1].i("ParameterType", 3) // root SRV t0, TLAS address
        params[2].child("DescriptorTable", "D3D12_ROOT_DESCRIPTOR_TABLE").apply {
            i("NumDescriptorRanges", 1)
            p("pDescriptorRanges", range.memory)
        }
        arena.serializeRoot(device, params, 3)
    }

    private fun pipeline(entry: String): Com = Arena.ofConfined().use { arena ->
        val code = arena.shader("$entry.dxil")
        val desc = arena.record("D3D12_COMPUTE_PIPELINE_STATE_DESC") {
            p("pRootSignature", root.segment)
            child("CS", "D3D12_SHADER_BYTECODE").apply {
                p("pShaderBytecode", code)
                l("BytecodeLength", code.byteSize())
            }
        }
        arena.create("ID3D12PipelineState") { iid, out ->
            device.call("CreateComputePipelineState", desc.memory, iid, out) as Int
        }
    }

    fun record(arena: Arena, frame: Frame, slot: Int): String {
        world.build(arena, frame, slot)
        for (target in targets) target.transition(arena, list, DX_UAV)
        val constants = RayScene.constants(frame, samples)
        val buffer = arena.allocate(RayScene.CONSTANT_BYTES.toLong(), 4)
        MemorySegment.copy(constants, 0, buffer, JAVA_FLOAT, 0, constants.size)
        fun bind() {
            list.call("SetDescriptorHeaps", 1, heaps)
            list.call("SetComputeRootSignature", root.segment)
            list.call("SetComputeRoot32BitConstants", 0, constants.size, buffer, 0)
            list.call("SetComputeRootShaderResourceView", 1, world.address)
            list.call("SetComputeRootDescriptorTable", 2, table)
        }
        fun dispatch(pipeline: Com, size: Size) {
            list.call("SetPipelineState", pipeline.segment)
            list.call("Dispatch", (size.width + 7) / 8, (size.height + 7) / 8, 1)
        }
        bind()
        dispatch(rays, frame.input)
        if (frame.capture) dispatch(checkNotNull(reference), frame.output)
        if (amd != null) {
            amd.record(arena, list, frame)
            bind()
            dispatch(checkNotNull(compose), frame.input)
        }
        list.call("ClearState", NULL)
        // DLSSD borrows all four G-buffers on the same command list.
        if (amd == null) for (image in layers.bindings) {
            if (image != layers.reference) image.transition(arena, list, DX_READ)
        }
        return if (amd == null) "DXR RayQuery" else "DXR + FSR indirect specular"
    }
}
