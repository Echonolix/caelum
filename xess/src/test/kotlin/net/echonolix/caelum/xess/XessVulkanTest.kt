package net.echonolix.caelum.xess

import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.xess.structs.*
import java.lang.reflect.Proxy
import kotlin.test.*

class XessVulkanTest {
    // A generated VkDevice implementation looks up real function pointers in its constructor.
    // Proxies supply only the relationships and primitive values consumed by the XeSS adapter.
    private class Handles {
        val instance: VkInstance = mock(10)
        val physical: VkPhysicalDevice = mock(20)
        val device: VkDevice = mock(30)
        val command: VkCommandBuffer = mock(40)
        val cache: VkPipelineCache = mock(50)
        val heap: VkDeviceMemory = mock(60)

        private inline fun <reified T : VkHandle<*>> mock(value: Long): T {
            val type = T::class.java
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
                when (method.name) {
                    "getValue" -> value
                    "getDevice" -> device
                    "getPhysicalDevice" -> physical
                    "getInstance" -> instance
                    else -> error("Unexpected mock invocation ${method.name}")
                }
            } as T
        }

        fun image(value: Long, width: Int = 320, height: Int = 160): XessVulkanImage = XessVulkanImage(
            mock<VkImage>(value), mock<VkImageView>(value + 1), VkFormat.R16G16B16A16_SFLOAT,
            width, height, aspectMask = 1, baseMipLevel = 3, levelCount = 2, baseArrayLayer = 5, layerCount = 4,
        )
    }

    @Test
    fun instanceAndDeviceRequirementsPreserveReturnedHeadAndCopyBorrowedNames() = XessStubs().use { sdk ->
        val handles = Handles()
        sdk.open(XessFunction.xessD3D12CreateContext).use { runtime ->
            val requests = runtime.vulkanInstanceRequirements()
            assertEquals(4206592, requests.minApiVersion)
            val extensions = runtime.vulkanDeviceExtensions(handles.physical)
            sdk.extensions.fill(0)
            assertEquals(listOf("VK_sample_one", "VK_sample_two"), requests.extensions)
            assertEquals(listOf("VK_sample_one"), extensions)
            val fromNull = runtime.vulkanDeviceFeatures(handles.physical)
            assertEquals(0L, sdk.head)
            val original = sdk.arena.allocate(128)
            val patched = runtime.vulkanDeviceFeatures(handles.physical, original)
            assertEquals(original.address(), sdk.head)
            assertEquals(fromNull.address(), patched.address())
            assertNotEquals(original.address(), patched.address())
            assertFailsWith<IllegalArgumentException> { runtime.vulkanDeviceFeatures(handles.physical, original.asReadOnly()) }
            assertFalse(sdk.unexpectedOut)
        }
    }

    @Test
    fun deviceOwnershipPipelineIdentityImageRangesAndResetHistory() = XessStubs().use { sdk ->
        val local = Handles()
        val other = Handles()
        sdk.open(XessFunction.xessD3D12CreateContext).use { runtime ->
            runtime.createVulkanContext(local.device).use { context ->
                val color = local.image(100)
                val motion = local.image(110)
                val output = local.image(120, 641, 328)
                val exposure = local.image(130, 1, 1)
                val mask = local.image(140)
                val depth = local.image(150)
                val flags = XessInitFlag.EXPOSURE_SCALE_TEXTURE.value or XessInitFlag.RESPONSIVE_PIXEL_MASK.value
                assertFailsWith<IllegalArgumentException> { context.buildPipelines(flags, pipelineCache = other.cache) }
                context.buildPipelines(flags, false, local.cache)
                assertEquals(1, sdk.builds)
                assertFalse(sdk.blocking)
                assertFailsWith<IllegalArgumentException> { context.initialize(640, 320, XessQuality.QUALITY, flags) }
                assertFailsWith<IllegalArgumentException> {
                    context.initialize(640, 320, XessQuality.QUALITY, flags, tempBufferHeap = other.heap, pipelineCache = local.cache)
                }
                context.initialize(
                    640, 320, XessQuality.QUALITY, flags, tempTextureHeap = local.heap,
                    textureHeapOffset = 0xbbbbccccaabbccdduL, pipelineCache = local.cache,
                )
                val settings = context.initParams()
                assertEquals(0xbbbbccccaabbccdduL, settings.textureHeapOffset)
                assertEquals(60L, settings.textureHeapAddress)
                assertEquals(50L, settings.pipelineLibraryOrCacheAddress)
                fun draw(command: VkCommandBuffer, image: XessVulkanImage) = context.execute(
                    command, image, motion, depth, output, 320, 160, 0.25f, -0.375f, true,
                    exposureTexture = exposure, responsiveMask = mask, origins = XessOrigins(output = XessCoordinate(1u, 8u)),
                )
                assertFailsWith<IllegalArgumentException> { draw(other.command, color) }
                assertFailsWith<IllegalArgumentException> { draw(local.command, other.image(100)) }
                assertFailsWith<IllegalArgumentException> { draw(local.command, local.image(100, 319)) }
                assertEquals(0, sdk.executeCount)
                assertEquals(0, draw(local.command, color))
                val p = sdk.vk
                assertEquals(100L, p.colorTexture.image._address)
                assertEquals(101L, p.colorTexture.imageView._address)
                assertEquals(VkFormat.R16G16B16A16_SFLOAT.value, p.colorTexture.format)
                assertEquals(3u, p.colorTexture.subresourceRange.baseMipLevel)
                assertEquals(4u, p.velocityTexture.subresourceRange.layerCount)
                assertEquals(641u, p.outputTexture.width)
                assertEquals(1u, p.resetHistory)
                assertEquals(1f, p.exposureScale)
                assertEquals(8u, p.outputColorBase.y)
                assertEquals(0u, p.reserved0.x)
                assertEquals(140L, p.responsivePixelMaskTexture.image._address)
                assertEquals(130L, p.exposureScaleTexture.image._address)
                val address = sdk.frameAddress
                context.initialize(640, 320, XessQuality.BALANCED, XessInitFlag.HIGH_RES_MV.value)
                context.execute(local.command, color, local.image(160, 640, 320), null, output, 320, 160, 0f, 0f, false)
                assertEquals(address, sdk.frameAddress)
                assertEquals(0L, p.depthTexture.image._address)
                assertEquals(0L, p.responsivePixelMaskTexture.image._address)
                assertEquals(0L, p.exposureScaleTexture.image._address)
                assertEquals(0u, p.resetHistory)
                assertEquals(0u, p.outputColorBase.y)
            }
            assertEquals(1, sdk.destroyCount)
            assertFalse(sdk.unexpectedOut)
        }
    }
}
