@file:OptIn(net.echonolix.caelum.UnsafeAPI::class)

package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NUInt32
import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComInterface
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.dxgi.com.Guid
import net.echonolix.caelum.dxgi.com.IUnknown
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.vulkan.enums.VkFormat
import net.echonolix.caelum.vulkan.flags.VkImageUsageFlags
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.VkHdrMetadataEXT
import net.echonolix.caelum.vulkan.structs.VkPresentInfoKHR
import net.echonolix.caelum.vulkan.structs.VkSwapchainCreateInfoKHR
import net.echonolix.caelum.vulkan.structs.imageExtent
import net.echonolix.caelum.vulkan.structs.width
import net.echonolix.caelum.vulkan.structs.height
import net.echonolix.caelum.vulkan.structs.pSwapchains
import net.echonolix.caelum.vulkan.structs.swapchainCount
import net.echonolix.caelum.vulkan.structs.oldSwapchain
import net.echonolix.caelum.vulkan.structs.maxLuminance
import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.reflect.Proxy
import kotlin.test.*

internal class FrameGenerationTest {
    @Test
    fun independentVersionChainsAndEmptyReplacementTable() {
        Arena.ofConfined().use { arena ->
            val scope = arena.asAllocateScope()
            val fg = FfxCreateContextDescFrameGenerationVersion.allocate(scope)
            val dx = FfxCreateContextDescFrameGenerationSwapChainVersionDX12.allocate(scope)
            val vk = FfxCreateContextDescFrameGenerationSwapChainVersionVK.allocate(scope)
            assertEquals(FFX_FRAMEGENERATION_VERSION, fg.version)
            assertEquals(FFX_FRAMEGENERATION_SWAPCHAIN_DX12_VERSION, dx.version)
            assertEquals(FFX_FRAMEGENERATION_SWAPCHAIN_VK_VERSION, vk.version)
            assertEquals(3, setOf(fg.header.type, dx.header.type, vk.header.type).size)
            val table = FfxQueryDescSwapchainReplacementFunctionsVK.allocate(scope)
            assertFailsWith<IllegalStateException> { FsrVkReplacements(table.ptr()) }
            val prep = FfxDispatchDescFrameGenerationPrepareV2.allocate(scope)
            assertEquals(FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION_PREPARE_V2, prep.header.type)
            assertEquals(12L, prep.cameraUp._address - prep.cameraPosition._address)
        }
    }

    @Test
    fun rejectsInvalidCameraGeometry() {
        assertFailsWith<IllegalArgumentException> { FsrCamera(forward = FsrVec3(0f, 0f, 0f)) }
        assertFailsWith<IllegalArgumentException> { FsrVec3(Float.NaN, 0f, 1f) }
    }
}

@Tag("framegeneration")
internal class FrameGenerationWitnessTest {
    private val id = 0x1_0000_0009L
    private val startCount = 0x8000000000000007uL
    private val render = FsrExtent(800, 450)
    private val display = FsrExtent(1280, 720)
    private val fgId = 0x80000000000000a1uL
    private val chainId = 0x80000000000000b2uL

    private fun frame(image: FsrResource, sequence: Long = id, enabled: Boolean = true) =
        FsrGenerationFrame(sequence, render, image, image, FsrJitter(0.25f, -0.125f), FsrJitter(800f, 450f),
            11.25f, 0.5f, 100f, 1.2f, reset = true, enabled = enabled, ui = image, uiFlags = 3u,
            camera = FsrCamera(position = FsrVec3(1f, -3f, 2f)))

    private class Witness(api: FsrApi) : AutoCloseable {
        val arena: Arena = Arena.ofShared()
        private val path = FgUpstream.out.resolve("fg-witness.dll")
        private val lookup = SymbolLookup.libraryLookup(path, arena)
        private val linker = Linker.nativeLinker()
        private fun bind(name: String, type: FunctionDescriptor) = linker.downcallHandle(lookup.find(name).orElseThrow(), type)
        val lib = FsrFrameGeneration(FsrRuntime(path, path, api, arena, lookup))
        private val mode = bind("witnessMode", FunctionDescriptor.ofVoid(JAVA_INT))
        private val count = bind("witnessState", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        private val obj = bind("witnessObject", FunctionDescriptor.of(ADDRESS, JAVA_INT))
        private val tick = bind("witnessPresent", FunctionDescriptor.of(JAVA_INT))

        fun setMode(value: Int) {
            mode.invokeExact(value)
        }
        fun state(key: Int): Int = count.invokeExact(key) as Int
        fun present(): Int = tick.invokeExact() as Int
        fun com(index: Int, name: String): ComRef<IUnknown> {
            val type = ComInterface<IUnknown>(name, Guid.parse("00000000-0000-0000-C000-000000000046"), 15)
            return ComRef.borrow(obj.invokeExact(index) as MemorySegment, type)
        }

        override fun close() = lib.close()
    }

    @Test
    fun dxgiAdoptionAndCrossThreadCallback() {
        Witness(FsrApi.D3D12).use { w ->
            val owner = Thread.currentThread()
            val backend = w.lib.d3d12(w.com(0, "ID3D12Device"))
            val command = w.com(2, "ID3D12GraphicsCommandList")
            val proxy = backend.createSwapchainForHwnd(w.com(4, "IDXGIFactory2"), w.com(1, "ID3D12CommandQueue"),
                MemorySegment.ofAddress(0x101), w.arena.allocate(128, 8), versionId = chainId)
            assertEquals(chainId, proxy.providerVersion.id)
            assertFailsWith<IllegalStateException> { w.lib.close() }
            assertFailsWith<IllegalArgumentException> { proxy.createFrameGeneration(render, display, 4u, versionId = 5u) }
            var composed = false
            proxy.createFrameGeneration(render, display, 4u, versionId = fgId, presentCallback = {
                assertNotSame(owner, Thread.currentThread())
                assertEquals(id.toULong(), it.frameID)
                assertEquals(1u.toUByte(), it.isGeneratedFrame)
                composed = true
                0u
            }).use { g ->
                assertEquals(fgId, g.providerVersion.id)
                assertFailsWith<IllegalStateException> { proxy.close() }
                assertFailsWith<IllegalStateException> { proxy.createFrameGeneration(render, display, 4u) }
                val image = g.image(w.com(3, "ID3D12Resource"))
                g.prepare(command, frame(image))
                assertFailsWith<IllegalArgumentException> { g.prepare(command, frame(image)) }
                assertEquals(0, w.present())
                g.checkCallbacks()
                assertTrue(composed)
                assertEquals(id, g.lastDispatchFrameId)
                assertEquals(1, g.dispatchCount)
                assertEquals(1, g.generatedFrames)
                g.prepare(command, frame(image, id + 1, false))
                assertEquals(0, w.present())
                assertEquals(1, g.dispatchCount)
            }
            proxy.close()
            proxy.close()
            assertEquals(1, w.state(0))
            assertFailsWith<IllegalStateException> { proxy.swapchain.address }
        }
    }

    private fun device(): VkDevice {
        val loader = VkDevice::class.java.classLoader
        val physical = Proxy.newProxyInstance(loader, arrayOf(VkPhysicalDevice::class.java)) { _, method, _ ->
            when (method.name) {
                "getNativeValue", "getValue" -> 0x100L
                else -> error("Unexpected physical device method $method")
            }
        }
        return Proxy.newProxyInstance(loader, arrayOf(VkDevice::class.java)) { self, method, _ ->
            when (method.name) {
                "getPhysicalDevice" -> physical
                "getDevice" -> self
                "getNativeValue", "getValue" -> 0x101L
                else -> error("Unexpected device method $method")
            }
        } as VkDevice
    }

    @Test
    fun replacementOnlyResizeAndReleaseAfterContext() {
        Witness(FsrApi.VULKAN).use { w ->
            val device = device()
            val scope = w.arena.asAllocateScope()
            val backend = w.lib.vulkan(device, MemorySegment.ofAddress(0x107))
            val queues = List(4) { FsrVkQueue(VkQueue.fromNativeData(device, 0x200L + it), 10u + it.toUInt()) }
            val info = VkSwapchainCreateInfoKHR.allocate(scope)
            info.imageExtent.width = 1280u
            info.imageExtent.height = 720u
            val old = VkSwapchainKHR.fromNativeData(device, 0x999)
            info.oldSwapchain = old
            fun create() = backend.createSwapchain(info.ptr(), queues[0], queues[1], queues[2], queues[3],
                versionId = chainId, replace = old)
            assertFailsWith<IllegalArgumentException> {
                backend.createSwapchain(info.ptr(), queues[0], queues[1], queues[2], queues[3], versionId = chainId)
            }
            assertFailsWith<IllegalArgumentException> {
                backend.createSwapchain(info.ptr(), queues[0], queues[1], queues[0], queues[3], versionId = chainId, replace = old)
            }
            w.setMode(1)
            assertFailsWith<IllegalStateException> { create() }
            assertEquals(1, w.state(0), "Partial table must release the proxy after destroying the context")
            w.setMode(0)
            val proxy = create()
            assertNotEquals(old.value, proxy.swapchain.value)
            assertEquals(listOf(0x111L, 0x222L), proxy.images().map { it.value })
            val index = w.arena.allocate(JAVA_INT)
            val semaphore = VkSemaphore.fromNativeData(device, 0x303)
            assertEquals(1000001003, proxy.acquire(ULong.MAX_VALUE, semaphore, null, NPointer<NUInt32>(index.address())))
            assertEquals(1, index.get(JAVA_INT, 0))
            val present = VkPresentInfoKHR.allocate(scope)
            present.swapchainCount = 1u
            val chain = w.arena.allocate(ADDRESS)
            present.pSwapchains = NPointer(chain.address())
            chain.set(ADDRESS, 0, MemorySegment.ofAddress(old.value))
            assertFailsWith<IllegalArgumentException> { proxy.present(queues[0].queue, present.ptr()) }
            chain.set(ADDRESS, 0, MemorySegment.ofAddress(proxy.swapchain.value))
            assertEquals(startCount, proxy.lastPresentCount())
            val hdr = VkHdrMetadataEXT.allocate(scope)
            hdr.maxLuminance = 741f
            proxy.setHdrMetadata(hdr.ptr())
            assertEquals(1, w.state(2))

            proxy.createFrameGeneration(render, display, 4u, versionId = fgId).use { g ->
                val command = VkCommandBuffer.fromNativeData(VkCommandPool.fromNativeData(device, 0x400), 0x401)
                val image = g.image(VkImage.fromNativeData(device, 0x111), VkFormat.R16G16B16A16_SFLOAT,
                    display, VkImageUsageFlags.SAMPLED)
                g.prepare(command, frame(image))
                assertEquals(0, proxy.present(queues[0].queue, present.ptr()))
                assertEquals(startCount + 2u, proxy.lastPresentCount())
                assertEquals(1, g.generatedFrames)
                assertFailsWith<IllegalStateException> { proxy.recreate(info.ptr()) }
                w.setMode(2)
                g.prepare(command, frame(image, id + 1))
                val failure = assertFailsWith<IllegalStateException> { proxy.present(queues[0].queue, present.ptr()) }
                assertEquals(6u, assertIs<FsrException>(failure.cause).code)
                assertEquals(1, g.dispatchCount)
            }
            info.oldSwapchain = proxy.swapchain
            val before = proxy.swapchain.value
            assertEquals(before, proxy.recreate(info.ptr()).value)
            assertEquals(1, w.state(1))
            proxy.close()
            proxy.close()
            assertEquals(1, w.state(0))
            assertFailsWith<IllegalStateException> { proxy.images() }
        }
    }
}
