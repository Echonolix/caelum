package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.fsr.structs.FfxAllocationCallbacks
import net.echonolix.caelum.fsr.structs.alloc
import net.echonolix.caelum.fsr.structs.dealloc
import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.nio.charset.StandardCharsets.UTF_16LE
import java.util.concurrent.FutureTask
import kotlin.test.*

internal class FsrCallbackTest {
    @Test
    fun messagesCopiedOnAWorkerAndFailuresReportedToOwner() {
        Arena.ofConfined().use { owner ->
            FsrCallbacks().use { callbacks ->
                var saved = ""
                callbacks.install({ kind, message ->
                    saved = "$kind/$message"
                    error("worker failure")
                }, null, owner.asAllocateScope())
                val call = Linker.nativeLinker().downcallHandle(callbacks.message, FsrCallbackDescriptors.MESSAGE)
                val task = FutureTask {
                    Arena.ofConfined().use { worker ->
                        val temporary = worker.allocateFrom("原始訊息", UTF_16LE)
                        call.invokeExact(0x80000007.toInt(), temporary)
                        temporary.fill(0)
                    }
                }
                Thread.ofPlatform().start(task)
                task.get()
                assertEquals("2147483655/原始訊息", saved)
                val error = assertFailsWith<IllegalStateException> { callbacks.checkFailure() }
                assertEquals("worker failure", error.cause?.message)
                callbacks.checkFailure()
            }
        }
    }

    @Test
    fun memoryFailureReturnsNullAndRetainsTheCause() {
        Arena.ofConfined().use { owner ->
            FsrCallbacks().use { callbacks ->
                val cause = UnsupportedOperationException("allocator failure")
                var freedNull = false
                callbacks.install(null, object : FsrAllocator {
                    override fun allocate(size: ULong): MemorySegment {
                        assertEquals(0x8000000000000009uL, size)
                        throw cause
                    }
                    override fun deallocate(address: MemorySegment) {
                        freedNull = address.address() == 0L
                    }
                }, owner.asAllocateScope())
                val raw = NPointer<FfxAllocationCallbacks>(callbacks.memory.address())
                val alloc = Linker.nativeLinker().downcallHandle(raw.alloc.segment, FsrCallbackDescriptors.ALLOC)
                val free = Linker.nativeLinker().downcallHandle(raw.dealloc.segment, FsrCallbackDescriptors.DEALLOC)
                val result = alloc.invokeExact(MemorySegment.NULL, Long.MIN_VALUE + 9) as MemorySegment
                assertEquals(0L, result.address())
                val error = assertFailsWith<IllegalStateException> { callbacks.checkFailure() }
                assertSame(cause, error.cause)
                free.invokeExact(MemorySegment.NULL, result)
                assertTrue(freedNull)
            }
        }
    }
}
