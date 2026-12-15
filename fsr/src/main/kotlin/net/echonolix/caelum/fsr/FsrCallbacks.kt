package net.echonolix.caelum.fsr

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.fsr.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import java.nio.charset.StandardCharsets.UTF_16LE
import java.util.concurrent.atomic.AtomicReference

/** Invoked on SDK threads. The message has already been copied from the borrowed Windows wchar_t*. */
public fun interface FsrMessageCallback {
    public fun onMessage(type: UInt, message: String)
}

/** The implementation must be thread-safe and retain each allocation until the matching deallocation. */
public interface FsrAllocator {
    /** Return aligned shared native memory, or [MemorySegment.NULL] on allocation failure. */
    public fun allocate(size: ULong): MemorySegment

    /** [address] is a pointer value only and may be null. */
    public fun deallocate(address: MemorySegment)
}

/** Windows x64 callback signatures for ffx_api.h and the two backend extension headers. */
public object FsrCallbackDescriptors {
    public val MESSAGE: FunctionDescriptor = FunctionDescriptor.ofVoid(JAVA_INT, ADDRESS)
    public val ALLOC: FunctionDescriptor = FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG)
    public val DEALLOC: FunctionDescriptor = FunctionDescriptor.ofVoid(ADDRESS, ADDRESS)
    public val DX12_RESOURCE_ALLOCATOR: FunctionDescriptor =
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    public val DX12_RESOURCE_DEALLOCATOR: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)
    public val DX12_HEAP_ALLOCATOR: FunctionDescriptor =
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_BOOLEAN, ADDRESS, ADDRESS)
    public val DX12_HEAP_DEALLOCATOR: FunctionDescriptor =
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG)
    public val CONSTANT_BUFFER_ALLOCATOR: FunctionDescriptor =
        FunctionDescriptor.of(FfxApiConstantBufferAllocation.layout, ADDRESS, JAVA_LONG)
    // These signatures are deliberately different from the DX12 callbacks. The
    // SDK declares these Vulkan slots as TODO, so only the raw descriptor is exposed.
    public val VK_RESOURCE_ALLOCATOR: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, JAVA_INT)
    public val VK_RESOURCE_DEALLOCATOR: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, JAVA_INT)
}

internal class FsrCallbacks : AutoCloseable {
    private val arena = Arena.ofShared()
    private val failure = AtomicReference<Throwable?>()
    private var messages: FsrMessageCallback? = null
    private var allocator: FsrAllocator? = null
    var message: MemorySegment = MemorySegment.NULL
        private set
    var memory: MemorySegment = MemorySegment.NULL
        private set

    fun install(messages: FsrMessageCallback?, allocator: FsrAllocator?, scope: AllocateScope) {
        if (messages != null) {
            this.messages = messages
            message = stub("receive", FsrCallbackDescriptors.MESSAGE)
        }
        if (allocator != null) {
            this.allocator = allocator
            memory = FfxAllocationCallbacks.allocate(scope) {
                alloc = stub("allocate", FsrCallbackDescriptors.ALLOC).pointer()
                dealloc = stub("deallocate", FsrCallbackDescriptors.DEALLOC).pointer()
            }.ptr().segment
        }
    }

    private fun stub(name: String, descriptor: FunctionDescriptor): MemorySegment {
        val method = MethodHandles.lookup().findVirtual(javaClass, name, descriptor.toMethodType()).bindTo(this)
        return Linker.nativeLinker().upcallStub(method, descriptor, arena)
    }

    @Suppress("unused")
    private fun receive(type: Int, text: MemorySegment) {
        try {
            val copy = if (text.address() == 0L) "" else text.reinterpret(131072).getString(0, UTF_16LE)
            messages!!.onMessage(type.toUInt(), copy)
        } catch (cause: Throwable) {
            failure.compareAndSet(null, cause)
        }
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    private fun allocate(userData: MemorySegment, size: Long): MemorySegment = try {
        allocator!!.allocate(size.toULong()).also {
            require(it.isNative && (it.address() == 0L || it.byteSize().toULong() >= size.toULong()))
        }
    } catch (cause: Throwable) {
        failure.compareAndSet(null, cause)
        MemorySegment.NULL
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    private fun deallocate(userData: MemorySegment, address: MemorySegment) {
        try {
            allocator!!.deallocate(address)
        } catch (cause: Throwable) {
            failure.compareAndSet(null, cause)
        }
    }

    fun checkFailure() {
        failure.getAndSet(null)?.let { throw IllegalStateException("FSR callback failed", it) }
    }

    // Called only after ffxDestroyContext has returned and the SDK will issue no more upcalls.
    override fun close() {
        arena.close()
        checkFailure()
    }
}
