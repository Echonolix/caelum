package net.echonolix.caelum.vulkan.handles

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.echonolix.caelum.*
import net.echonolix.caelum.vulkan.enums.VkObjectType

class VulkanHandleTest {
    // A real VkDevice constructor resolves vkGetDeviceProcAddr through its parent instance.
    // Keep synthetic values entirely on the CPU side of both function-table boundaries.
    private val rawInstance = VkInstanceHandle.fromNativeData(0x1200)
    private val instance = object : VkInstance, VkInstanceHandle by rawInstance {
        override val funcContainer: VkInstanceFuncContainer get() = error("No instance calls")
    }
    private val physical = VkPhysicalDevice.fromNativeData(instance, 0x3400)
    private val rawDevice = VkDeviceHandle.fromNativeData(0x5600)
    private val device = object : VkDevice, VkDeviceHandle by rawDevice, VkPhysicalDeviceContainer by physical {
        override val funcContainer: VkDeviceFuncContainer get() = error("No device calls")
    }

    @Test fun generatedViewsShareBitsWithoutChangingKindParentOrDescriptor() {
        val bits = Long.MIN_VALUE + 0x12345678L
        val raw = VkSemaphoreHandle.fromNativeData(bits)
        val owned = VkSemaphore.fromNativeData(device, bits)
        assertSame(device, owned.device)
        assertSame(instance, owned.instance)
        assertSame(physical, owned.physicalDevice)
        assertEquals(bits, owned.value)
        assertEquals(bits, raw.nativeValue)
        assertEquals(bits, owned.nativeValue)
        assertEquals(bits, VkSemaphoreHandle.toNativeData(owned))
        assertEquals(0L, VkSemaphoreHandle.toNativeData(null))
        assertEquals(VkObjectType.SEMAPHORE, raw.objectType)
        assertEquals<VkSemaphoreHandle>(raw, owned)
        assertEquals(raw.hashCode(), owned.hashCode())
        assertFalse(owned.equals(VkImage.fromNativeData(device, bits)))
        assertFalse(owned.equals(VkSemaphore.fromNativeData(device, bits + 1)))
        assertEquals(0L, VkSemaphoreHandle.fromNativeData(0L).nativeValue)
    }

    @Test fun delegatedHandleStillReadsTheImplementationsOwnValue() {
        val base = VkSemaphore.fromNativeData(device, 0x54321L)
        var next = 0x789abL
        val external = object : VkSemaphore by base {
            override val value: Long get() = next
        }
        assertEquals(next, external.nativeValue)
        next = -19L
        assertEquals(next, external.nativeValue)
        assertEquals(next, VkSemaphoreHandle.toNativeData(external))
        assertEquals(0x54321L, base.nativeValue)
    }

    @Test fun primitiveReadsAcrossGeneratedKindsDoNotBoxPerElement() {
        val handles = arrayOf<VkHandle<*>>(
            rawInstance, physical, rawDevice, VkSemaphore.fromNativeData(device, 0x7800),
            VkImageHandle.fromNativeData(0x9a00), VkBufferHandle.fromNativeData(0xbc00)
        )
        fun sum(): Long {
            var value = 0L
            for (handle in handles) value += handle.nativeValue
            return value
        }
        val expected = 0x1200L + 0x3400L + 0x5600L + 0x7800L + 0x9a00L + 0xbc00L
        repeat(16_384) { check(sum() == expected) }
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        assertTrue(bean.isThreadAllocatedMemorySupported && bean.isThreadAllocatedMemoryEnabled)
        var checksum = 0L
        val start = bean.currentThreadAllocatedBytes
        repeat(65_536) { checksum += sum() }
        val bytes = bean.currentThreadAllocatedBytes - start
        assertEquals(65_536 * expected, checksum)
        println("VULKAN_HANDLE_READ handles=${65_536 * handles.size} bytes=$bytes")
        assertTrue(start >= 0L && bytes in 0L..1024L)
    }
}
