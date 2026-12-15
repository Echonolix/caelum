@file:OptIn(net.echonolix.caelum.UnsafeAPI::class)

package net.echonolix.caelum.vulkan

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.vulkan.handles.*
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import kotlin.test.*

class VkLoaderTest {
    private class Trampolines(private val arena: Arena, private val token: Long) {
        val requests = mutableListOf<Pair<Long, String>>()
        private fun stub(name: String, fd: FunctionDescriptor): MemorySegment {
            val handle = MethodHandles.lookup().findVirtual(javaClass, name, fd.toMethodType()).bindTo(this)
            return Linker.nativeLinker().upcallStub(handle, fd, arena)
        }

        private val create = stub("createInstance", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG))
        private val wait = stub("deviceWaitIdle", FunctionDescriptor.of(JAVA_INT, JAVA_LONG))
        val instance = stub("resolve", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG))
        val device = stub("resolveDevice", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG))

        fun resolve(owner: Long, name: Long): Long {
            val entry = MemorySegment.ofAddress(name).reinterpret(256).getString(0)
            requests += owner to entry
            return when (entry) {
                "vkGetDeviceProcAddr" -> device.address()
                "vkDeviceWaitIdle" -> 0L
                else -> create.address() // Other global functions are resolved but never called.
            }
        }

        fun resolveDevice(owner: Long, name: Long): Long {
            val entry = MemorySegment.ofAddress(name).reinterpret(256).getString(0)
            requests += owner to entry
            return if (entry == "vkDeviceWaitIdle") wait.address() else 0L
        }

        fun createInstance(info: Long, allocator: Long, result: Long): Int {
            if (info == 0L || allocator != 0L) return -3
            MemorySegment.ofAddress(result).reinterpret(8).set(JAVA_LONG, 0, token)
            return 0
        }

        fun deviceWaitIdle(owner: Long): Int = if (owner == token + 2) 0 else -4
    }

    @Test fun separateLoadersReachTheirOwnDevicesWithAndWithoutDeviceOverride(): Unit = Arena.ofConfined().use { arena ->
        val first = Trampolines(arena, 100L)
        val second = Trampolines(arena, 200L)
        val a = VkLoader.fromProcAddress(first.instance)
        val b = VkLoader.fromProcAddress(second.instance, second.device)
        for ((loader, token) in listOf(a to 100L, b to 200L)) {
            val instance = loader.createInstance(NPointer(arena.allocate(128).address()), null).getOrThrow()
            assertEquals(token, instance.nativeValue)
            val physical = VkPhysicalDevice.fromNativeData(instance, token + 1)
            val device = VkDevice.fromNativeData(physical, token + 2)
            device.deviceWaitIdle().getOrThrow()
        }
        assertEquals(listOf(100L to "vkGetDeviceProcAddr", 102L to "vkDeviceWaitIdle"), first.requests.filter { it.first != 0L })
        assertEquals(listOf(202L to "vkDeviceWaitIdle"), second.requests.filter { it.first != 0L })
        assertFailsWith<IllegalArgumentException> { VkLoader.fromProcAddress(MemorySegment.NULL) }
        assertFailsWith<IllegalArgumentException> { VkLoader.fromProcAddress(first.instance, MemorySegment.NULL) }
        assertFailsWith<IllegalStateException> { VkLoader.fromProcAddress(second.device) }
    }
}
