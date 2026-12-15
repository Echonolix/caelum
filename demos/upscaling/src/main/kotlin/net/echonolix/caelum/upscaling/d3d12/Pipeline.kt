package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.upscaling.Lifetime
import net.echonolix.caelum.upscaling.scene.Frame
import net.echonolix.caelum.upscaling.scene.Scene
import net.echonolix.caelum.upscaling.scene.Size
import net.echonolix.caelum.upscaling.shader
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*

internal class DescriptorHeap(
    life: Lifetime,
    device: Com,
    kind: Int,
    count: Int,
) {
    val heap: Com
    private val cpu: Long
    private val gpu: Long
    private val stride = device.call("GetDescriptorHandleIncrementSize", kind) as Int
    private val arena = life.arena

    init {
        val desc = arena.record("D3D12_DESCRIPTOR_HEAP_DESC") {
            i("Type", kind)
            i("NumDescriptors", count)
            i("Flags", if (kind == 0) 1 else 0)
        }
        heap = life.own(arena.create("ID3D12DescriptorHeap") { iid, out ->
            device.call("CreateDescriptorHeap", desc.memory, iid, out) as Int
        })
        // The C vtable exposes both handle returns via an explicit return buffer.
        val result = arena.record("D3D12_CPU_DESCRIPTOR_HANDLE")
        heap.call("GetCPUDescriptorHandleForHeapStart", result.memory)
        cpu = result.long("ptr")
        gpu = if (kind == 0) {
            val value = arena.record("D3D12_GPU_DESCRIPTOR_HANDLE")
            heap.call("GetGPUDescriptorHandleForHeapStart", value.memory)
            value.long("ptr")
        } else 0
    }

    fun cpu(index: Int): MemorySegment = arena.allocateFrom(JAVA_LONG, cpu + index * stride)
    fun gpu(index: Int): MemorySegment {
        check(gpu != 0L)
        return arena.allocateFrom(JAVA_LONG, gpu + index * stride)
    }
}

internal fun Arena.serializeRoot(device: Com, params: Record, count: Int): Com {
    val desc = record("D3D12_ROOT_SIGNATURE_DESC") {
        i("NumParameters", count)
        p("pParameters", params.memory)
    }
    val blob = allocate(ADDRESS)
    val errors = allocate(ADDRESS)
    val status = Dx.call("D3D12SerializeRootSignature", desc.memory, 1, blob, errors)
    val error = errors.get(ADDRESS, 0)
    val type = Dx.type("ID3D10Blob")
    val text = if (error.address() == 0L) "" else ComPtr.adopt(error, type).use {
        val bytes = it.call("GetBufferSize") as Long
        (it.call("GetBufferPointer") as MemorySegment).reinterpret(bytes).getString(0)
    }
    HResult(status).check("D3D12SerializeRootSignature $text")
    return ComPtr.adopt(blob.get(ADDRESS, 0), type).use {
        val data = it.call("GetBufferPointer") as MemorySegment
        val bytes = it.call("GetBufferSize") as Long
        create("ID3D12RootSignature") { iid, out ->
            device.call("CreateRootSignature", 0, data, bytes, iid, out) as Int
        }
    }
}

internal class Pipelines(life: Lifetime, private val device: Com, materialMask: Boolean) {
    private val sceneTargets = if (materialMask) 3 else 2
    private val sceneShader = if (materialMask) "SceneMaskPS.dxil" else "ScenePS.dxil"
    private val root = life.own(rootSignature())
    private val scene = life.own(pipeline(scene = true))
    private val display = life.own(pipeline(scene = false))

    private fun rootSignature(): Com = Arena.ofConfined().use { arena ->
        val range = arena.record("D3D12_DESCRIPTOR_RANGE") { i("NumDescriptors", 1) }
        val params = arena.record("D3D12_ROOT_PARAMETER", 2)
        params[0].apply {
            i("ParameterType", 1) // 32BIT_CONSTANTS
            child("Constants", "D3D12_ROOT_CONSTANTS").i("Num32BitValues", Scene.CONSTANT_BYTES / 4)
        }
        params[1].apply {
            i("ShaderVisibility", 5) // PIXEL
            child("DescriptorTable", "D3D12_ROOT_DESCRIPTOR_TABLE").apply {
                i("NumDescriptorRanges", 1)
                p("pDescriptorRanges", range.memory)
            }
        }
        arena.serializeRoot(device, params, 2)
    }

    private fun pipeline(scene: Boolean): Com = Arena.ofConfined().use { arena ->
        val desc = arena.record("D3D12_GRAPHICS_PIPELINE_STATE_DESC") {
            p("pRootSignature", root.segment)
            for ((slot, file) in listOf("VS" to "SceneVS.dxil", "PS" to if (scene) sceneShader else "DisplayPS.dxil")) {
                val code = arena.shader(file)
                child(slot, "D3D12_SHADER_BYTECODE").apply {
                    p("pShaderBytecode", code)
                    l("BytecodeLength", code.byteSize())
                }
            }
            child("BlendState", "D3D12_BLEND_DESC").apply {
                child("RenderTarget", "D3D12_RENDER_TARGET_BLEND_DESC").apply {
                    i("SrcBlend", 2)
                    i("DestBlend", 1)
                    i("BlendOp", 1)
                    i("SrcBlendAlpha", 2)
                    i("DestBlendAlpha", 1)
                    i("BlendOpAlpha", 1)
                    i("LogicOp", 4)
                    u8("RenderTargetWriteMask", 15)
                }
            }
            i("SampleMask", -1)
            child("RasterizerState", "D3D12_RASTERIZER_DESC").apply {
                i("FillMode", 3)
                i("CullMode", 1)
                i("DepthClipEnable", 1)
            }
            child("DepthStencilState", "D3D12_DEPTH_STENCIL_DESC").apply {
                i("DepthEnable", if (scene) 1 else 0)
                i("DepthWriteMask", if (scene) 1 else 0)
                i("DepthFunc", 8) // ALWAYS, depth comes from ScenePS
                for (face in listOf("FrontFace", "BackFace")) {
                    child(face, "D3D12_DEPTH_STENCILOP_DESC").apply {
                        i("StencilFailOp", 1)
                        i("StencilDepthFailOp", 1)
                        i("StencilPassOp", 1)
                        i("StencilFunc", 8)
                    }
                }
            }
            i("PrimitiveTopologyType", 3)
            i("NumRenderTargets", if (scene) sceneTargets else 1)
            i("RTVFormats", if (scene) DX_RGBA16F else DX_RGBA8)
            if (scene) {
                i("RTVFormats", DX_RG16F, 1)
                if (sceneTargets == 3) i("RTVFormats", DX_R8_UNORM, 2)
                i("DSVFormat", DX_D32)
            }
            child("SampleDesc", "DXGI_SAMPLE_DESC").i("Count", 1)
        }
        arena.create("ID3D12PipelineState") { iid, out ->
            device.call("CreateGraphicsPipelineState", desc.memory, iid, out) as Int
        }
    }

    fun draw(
        list: Com,
        arena: Arena,
        frame: Frame,
        size: Size,
        rtv: MemorySegment,
        dsv: MemorySegment = NULL,
        views: DescriptorHeap? = null,
        source: MemorySegment = NULL,
        directOutput: Boolean = false,
        layer: Int = 0,
    ) {
        val viewport = arena.record("D3D12_VIEWPORT") {
            f("Width", size.width.toFloat())
            f("Height", size.height.toFloat())
            f("MaxDepth", 1f)
        }
        val rect = arena.allocateFrom(JAVA_INT, 0, 0, size.width, size.height)
        val constants = frame.constants(directOutput, layer)
        val buffer = arena.allocate(Scene.CONSTANT_BYTES.toLong(), 4)
        MemorySegment.copy(constants, 0, buffer, JAVA_FLOAT, 0, constants.size)
        list.call("SetPipelineState", (if (views == null) scene else display).segment)
        list.call("SetGraphicsRootSignature", root.segment)
        list.call("SetGraphicsRoot32BitConstants", 0, constants.size, buffer, 0)
        if (views != null) {
            list.call("SetDescriptorHeaps", 1, arena.allocateFrom(ADDRESS, views.heap.segment))
            list.call("SetGraphicsRootDescriptorTable", 1, source)
        }
        list.call("RSSetViewports", 1, viewport.memory)
        list.call("RSSetScissorRects", 1, rect)
        list.call("OMSetRenderTargets", if (views == null) sceneTargets else 1, rtv, 1, dsv)
        list.call("IASetPrimitiveTopology", 4)
        list.call("DrawInstanced", 3, 1, 0, 0)
        list.call("OMSetRenderTargets", 0, NULL, 0, NULL)
    }
}
