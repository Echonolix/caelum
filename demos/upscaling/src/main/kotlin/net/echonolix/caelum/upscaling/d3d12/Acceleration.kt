package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*

private const val DX_ACCELERATION_STRUCTURE = 0x400000
private const val DX_GENERIC_READ = 0xac3

private class Upload(life: Lifetime, device: Com, private val bytes: Long) {
    private val resource = life.buffer(device, bytes, 2, DX_GENERIC_READ)
    val address = resource.call("GetGPUVirtualAddress") as Long

    fun write(arena: Arena, fill: (MemorySegment) -> Unit) {
        val mapped = arena.allocate(ADDRESS)
        resource.succeed("Map", 0, arena.record("D3D12_RANGE").memory, mapped)
        try {
            fill(mapped.get(ADDRESS, 0).reinterpret(bytes))
        } finally {
            resource.call("Unmap", 0, NULL)
        }
    }
}

private class AccelerationStructure(life: Lifetime, device: Com, inputs: Record) {
    private val desc: Record
    val address: Long

    init {
        val arena = life.arena
        val info = arena.record("D3D12_RAYTRACING_ACCELERATION_STRUCTURE_PREBUILD_INFO")
        device.call("GetRaytracingAccelerationStructurePrebuildInfo", inputs.memory, info.memory)
        val result = life.buffer(device, info.long("ResultDataMaxSizeInBytes"), 1, DX_ACCELERATION_STRUCTURE, 4)
        // Buffers promote from COMMON to UAV at the first build and decay after submission.
        val scratch = life.buffer(device, info.long("ScratchDataSizeInBytes"), 1, 0, 4)
        address = result.call("GetGPUVirtualAddress") as Long
        check(address != 0L && address % 256 == 0L)
        desc = arena.record("D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_DESC") {
            l("DestAccelerationStructureData", address)
            l("ScratchAccelerationStructureData", scratch.call("GetGPUVirtualAddress") as Long)
            child("Inputs", "D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS").memory.copyFrom(inputs.memory)
        }
    }

    fun build(list: Com, instanceAddress: Long? = null) {
        if (instanceAddress != null) {
            desc.child("Inputs", "D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS")
                .l("InstanceDescs", instanceAddress)
        }
        list.call("BuildRaytracingAccelerationStructure", desc.memory, 0, NULL)
    }
}

/** A per-slot upload is safe to overwrite only after that slot's application fence. */
internal class DirectWorld(life: Lifetime, dx: DirectRenderer) {
    private val device = life.own(dx.device.queryInterface(Dx.type("ID3D12Device5")))
    private val list = life.own(dx.list.queryInterface(Dx.type("ID3D12GraphicsCommandList4")))
    private val vertices = Upload(life, device, RayScene.vertices.size * 4L)
    private val instances = List(IN_FLIGHT) { Upload(life, device, RayScene.INSTANCE_BUFFER_BYTES.toLong()) }
    private val blas: AccelerationStructure
    private val tlas: AccelerationStructure
    private val barrier = life.arena.record("D3D12_RESOURCE_BARRIER") { i("Type", 2) } // global UAV barrier
    private var built = false
    val address get() = tlas.address

    init {
        val arena = life.arena
        val layout = arena.record("D3D12_RAYTRACING_INSTANCE_DESC")
        check(layout.size == RayScene.INSTANCE_BYTES.toLong() &&
            layout.address("AccelerationStructure").address() - layout.memory.address() == 56L)
        vertices.write(arena) { MemorySegment.copy(RayScene.vertices, 0, it, JAVA_FLOAT, 0, RayScene.vertices.size) }
        val geometry = arena.record("D3D12_RAYTRACING_GEOMETRY_DESC") {
            i("Flags", 1) // OPAQUE
            child("Triangles", "D3D12_RAYTRACING_GEOMETRY_TRIANGLES_DESC").apply {
                i("VertexFormat", 6) // R32G32B32_FLOAT, no indices
                i("VertexCount", RayScene.vertices.size / 3)
                child("VertexBuffer", "D3D12_GPU_VIRTUAL_ADDRESS_AND_STRIDE").apply {
                    l("StartAddress", vertices.address)
                    l("StrideInBytes", 12)
                }
            }
        }
        blas = AccelerationStructure(life, device, arena.record("D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS") {
            i("Type", 1)
            i("NumDescs", 1)
            p("pGeometryDescs", geometry.memory)
        })
        tlas = AccelerationStructure(life, device, arena.record("D3D12_BUILD_RAYTRACING_ACCELERATION_STRUCTURE_INPUTS") {
            i("NumDescs", RayScene.INSTANCE_COUNT)
            l("InstanceDescs", instances.first().address)
        })
    }

    fun build(arena: Arena, frame: Frame, slot: Int) {
        val upload = instances[slot]
        upload.write(arena) { RayScene.writeInstances(it, frame, blas.address) }
        if (!built) {
            blas.build(list)
            built = true
        }
        // First build depends on the BLAS. Subsequent builds also reuse the TLAS and scratch.
        list.call("ResourceBarrier", 1, barrier.memory)
        tlas.build(list, upload.address)
        list.call("ResourceBarrier", 1, barrier.memory)
    }
}
