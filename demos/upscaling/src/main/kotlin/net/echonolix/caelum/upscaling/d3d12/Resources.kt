package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.Scene
import net.echonolix.caelum.upscaling.scene.Size
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*

internal const val DX_RGBA16F = 10
internal const val DX_RG16F = 34
internal const val DX_R32_TYPELESS = 39
internal const val DX_D32 = 40
internal const val DX_R32F = 41
internal const val DX_RGBA8 = 28
internal const val DX_R8_UNORM = 61
internal const val DX_RENDER = 4
internal const val DX_UAV = 8
internal const val DX_DEPTH = 16
internal const val DX_READ = 64
internal const val DX_PIXEL = 128
internal const val DX_COPY_DST = 1024
internal const val DX_COPY_SRC = 2048

private fun Arena.committed(device: Com, desc: Record, initial: Int, heapType: Int): Com {
    val heap = record("D3D12_HEAP_PROPERTIES") {
        i("Type", heapType)
        i("CreationNodeMask", 1)
        i("VisibleNodeMask", 1)
    }
    val clearColor = when {
        desc.int("Flags") and 1 == 0 -> null
        desc.int("Format") == DX_R32F -> 1f
        desc.int("Flags") and 5 == 5 -> Scene.SENTINEL
        else -> null
    }
    val clear = if (clearColor == null) NULL else record("D3D12_CLEAR_VALUE") {
        i("Format", desc.int("Format"))
        val rgba = address("Color")
        for (channel in 0L..3L) rgba.setAtIndex(JAVA_FLOAT, channel, clearColor)
    }.memory
    return create("ID3D12Resource") { iid, out ->
        device.call("CreateCommittedResource", heap.memory, 0, desc.memory, initial, clear, iid, out) as Int
    }
}

internal class Texture(
    val resource: Com,
    val size: Size,
    val format: Pixels,
    private var state: Int,
) {
    fun transition(arena: Arena, list: Com, to: Int) {
        if (state == to) return
        val barrier = arena.record("D3D12_RESOURCE_BARRIER") {
            child("Transition", "D3D12_RESOURCE_TRANSITION_BARRIER").apply {
                p("pResource", resource.segment)
                i("Subresource", -1)
                i("StateBefore", state)
                i("StateAfter", to)
            }
        }
        list.call("ResourceBarrier", 1, barrier.memory)
        state = to
    }

    fun uavBarrier(arena: Arena, list: Com) {
        check(state == DX_UAV)
        val barrier = arena.record("D3D12_RESOURCE_BARRIER") {
            i("Type", 2)
            child("UAV", "D3D12_RESOURCE_UAV_BARRIER").p("pResource", resource.segment)
        }
        list.call("ResourceBarrier", 1, barrier.memory)
    }
}

internal fun Lifetime.texture(device: Com, size: Size, format: Int, pixels: Pixels, flags: Int): Texture {
    val desc = arena.record("D3D12_RESOURCE_DESC") {
        i("Dimension", 3)
        l("Width", size.width.toLong())
        i("Height", size.height)
        u16("DepthOrArraySize", 1)
        u16("MipLevels", 1)
        i("Format", format)
        child("SampleDesc", "DXGI_SAMPLE_DESC").i("Count", 1)
        i("Flags", flags)
    }
    return Texture(own(arena.committed(device, desc, 0, 1)), size, pixels, 0)
}

internal fun Lifetime.readbackBuffer(device: Com, bytes: Long): Com = buffer(device, bytes, 3, DX_COPY_DST)

internal fun Lifetime.buffer(device: Com, bytes: Long, heap: Int, state: Int, flags: Int = 0): Com {
    require(bytes > 0)
    val desc = arena.record("D3D12_RESOURCE_DESC") {
        i("Dimension", 1)
        l("Width", bytes)
        i("Height", 1)
        u16("DepthOrArraySize", 1)
        u16("MipLevels", 1)
        child("SampleDesc", "DXGI_SAMPLE_DESC").i("Count", 1)
        i("Layout", 1)
        i("Flags", flags)
    }
    return own(arena.committed(device, desc, state, heap))
}

internal class Readback(life: Lifetime, device: Com, private val texture: Texture) {
    private val buffer: Com
    private val pitch: Int
    private val offset: Long
    private val bytes: Long
    private val dst: Record
    private val src: Record

    init {
        val arena = life.arena
        val desc = arena.record("D3D12_RESOURCE_DESC")
        texture.resource.call("GetDesc", desc.memory)
        val rows = arena.allocate(JAVA_INT)
        val rowBytes = arena.allocate(JAVA_LONG)
        val total = arena.allocate(JAVA_LONG)
        val layout = arena.record("D3D12_PLACED_SUBRESOURCE_FOOTPRINT")
        device.call("GetCopyableFootprints", desc.memory, 0, 1, 0L, layout.memory, rows, rowBytes, total)
        offset = layout.long("Offset")
        pitch = layout.child("Footprint", "D3D12_SUBRESOURCE_FOOTPRINT").int("RowPitch")
        bytes = total.get(JAVA_LONG, 0)
        check(rows.get(JAVA_INT, 0) == texture.size.height)
        check(rowBytes.get(JAVA_LONG, 0) == texture.size.width.toLong() * texture.format.bytes)
        check(pitch >= rowBytes.get(JAVA_LONG, 0) && pitch % 256 == 0)
        buffer = life.readbackBuffer(device, bytes)
        dst = arena.record("D3D12_TEXTURE_COPY_LOCATION") {
            p("pResource", buffer.segment)
            i("Type", 1)
            child("PlacedFootprint", "D3D12_PLACED_SUBRESOURCE_FOOTPRINT").memory.copyFrom(layout.memory)
        }
        src = arena.record("D3D12_TEXTURE_COPY_LOCATION") { p("pResource", texture.resource.segment) }
    }

    fun recordCopy(arena: Arena, list: Com) {
        texture.transition(arena, list, DX_COPY_SRC)
        list.call("CopyTextureRegion", dst.memory, 0, 0, 0, src.memory, NULL)
    }

    fun read(arena: Arena): Image {
        val mapped = arena.allocate(ADDRESS)
        val range = arena.record("D3D12_RANGE") { l("End", bytes) }
        buffer.succeed("Map", 0, range.memory, mapped)
        try {
            val memory = mapped.get(ADDRESS, 0).reinterpret(bytes).asSlice(offset)
            val size = texture.size
            val data = memory.copyRows(size.width * texture.format.bytes, size.height, pitch)
            return Image(size, texture.format, texture.resource.address, pitch, data)
        } finally {
            range.l("End", 0L)
            buffer.call("Unmap", 0, range.memory)
        }
    }
}
