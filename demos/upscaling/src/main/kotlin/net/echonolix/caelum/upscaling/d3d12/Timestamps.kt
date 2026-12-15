package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.*
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.*

internal class Timestamps(life: Lifetime, device: Com, queue: Com, evidence: Evidence) {
    private val heap: Com
    private val buffers = List(IN_FLIGHT) { life.readbackBuffer(device, 16L) }
    private val nsPerTick: Double

    init {
        val arena = life.arena
        val rate = arena.allocate(JAVA_LONG)
        queue.succeed("GetTimestampFrequency", rate)
        val hz = rate.get(JAVA_LONG, 0)
        check(hz > 0L)
        evidence.meta("timestampHz", hz)
        nsPerTick = 1_000_000_000.0 / hz
        val desc = arena.record("D3D12_QUERY_HEAP_DESC") {
            i("Type", 1) // D3D12_QUERY_HEAP_TYPE_TIMESTAMP
            i("Count", IN_FLIGHT * 2)
        }
        heap = life.own(arena.create("ID3D12QueryHeap") { iid, out ->
            device.call("CreateQueryHeap", desc.memory, iid, out) as Int
        })
    }

    fun begin(list: Com, slot: Int) {
        list.call("EndQuery", heap.segment, 2, slot * 2) // D3D12_QUERY_TYPE_TIMESTAMP
    }

    fun end(list: Com, slot: Int) {
        list.call("EndQuery", heap.segment, 2, slot * 2 + 1)
        list.call("ResolveQueryData", heap.segment, 2, slot * 2, 2, buffers[slot].segment, 0L)
    }

    fun read(arena: Arena, slot: Int): Long {
        val mapped = arena.allocate(ADDRESS)
        val range = arena.record("D3D12_RANGE") { l("End", 16L) }
        val buffer = buffers[slot]
        buffer.succeed("Map", 0, range.memory, mapped)
        try {
            val data = mapped.get(ADDRESS, 0).reinterpret(16)
            return elapsedNs(data.get(JAVA_LONG, 0), data.get(JAVA_LONG, 8), nsPerTick)
        } finally {
            range.l("End", 0L)
            buffer.call("Unmap", 0, range.memory)
        }
    }
}
