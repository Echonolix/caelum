package net.echonolix.caelum.xess

import net.echonolix.caelum.dxgi.com.ComPtr
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.dxgi.com.IUnknown
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.Executors
import kotlin.test.*

class XessContextTest {
    @Test
    fun loadFailuresAreScopedAndRetryable() {
        assertFailsWith<XessLoadException> { XessRuntime.load(Path.of("build/does-not-exist/libxess.dll")) }
        assertFailsWith<XessLoadException> { XessRuntime.load(Path.of("include/caelum_xess.h")) }
        lateinit var rejectedScope: MemorySegment.Scope
        val exception = assertFailsWith<XessLoadException> {
            XessRuntime.open(Path.of("no-version")) {
                rejectedScope = it.scope()
                SymbolLookup { Optional.empty() }
            }
        }
        assertContains(exception.message.orEmpty(), "xessGetVersion")
        assertFalse(rejectedScope.isAlive)
        XessStubs().use { sdk ->
            val runtime = sdk.open(XessFunction.xessVKCreateContext, XessFunction.xessVKGetRequiredInstanceExtensions)
            assertEquals(XessVersion(2, 5, 0xfedc, 0), runtime.version())
            assertEquals(listOf("xessGetVersion"), sdk.symbols)
            assertFailsWith<XessLoadException> { runtime.vulkanInstanceRequirements() }
            runtime.createD3D12Context(sdk.com()).use { assertTrue(it.isOptimalDriver()) }
            assertEquals(1, sdk.destroyCount)
            runtime.close()
            runtime.close()
            assertFailsWith<IllegalStateException> { runtime.version() }
            assertFailsWith<IllegalStateException> { runtime.raw.xessGetVersion(MemorySegment.NULL) }
            sdk.open().use { assertEquals(2, it.version().major) }
        }
    }

    @Test
    fun failureStatusNeverTransfersOwnershipAndUnknownValuesSurvive() = XessStubs().use { sdk ->
        sdk.open(XessFunction.xessDestroyContext).use { runtime ->
            assertFailsWith<XessLoadException> { runtime.createD3D12Context(sdk.com()) }
            assertEquals(0, sdk.createCount)
        }
        sdk.open(XessFunction.xessD3D12Execute).use { runtime ->
            assertFailsWith<XessLoadException> { runtime.createD3D12Context(sdk.com()) }
            assertEquals(0, sdk.createCount)
        }
        sdk.open().use { runtime ->
            sdk.createCode = -4809
            val error = assertFailsWith<XessException> { runtime.createD3D12Context(sdk.com()) }
            assertEquals(-4809, error.code)
            assertEquals(XessBackend.D3D12, error.backend)
            assertContains(error.message.orEmpty(), "-4809")
            sdk.createCode = 0
            sdk.returnNullContext = true
            assertFailsWith<IllegalStateException> { runtime.createD3D12Context(sdk.com()) }
            sdk.returnNullContext = false
            sdk.initCode = -5
            assertFailsWith<XessException> {
                runtime.createD3D12Context(sdk.com()).use { it.initialize(1920, 1080, XessQuality.QUALITY) }
            }
            assertEquals(1, sdk.destroyCount)
            runtime.createD3D12Context(sdk.com()).use { context ->
                assertFailsWith<XessException> { context.initialize(1920, 1080, XessQuality.QUALITY) }
                assertFailsWith<IllegalStateException> { context.buildPipelines() }
                assertFailsWith<IllegalStateException> { context.initParams() }
                sdk.initCode = 0
                context.initialize(1920, 1080, XessQuality.QUALITY)
                assertEquals(1080, context.initParams().height)
            }
            assertEquals(2, sdk.destroyCount)
            assertFalse(sdk.unexpectedOut)
        }
    }

    @Test
    fun closingIsOwnerConfinedAndKeepsTheRuntimePinnedUntilSuccessfulDestroy(): Unit = XessStubs().use { sdk ->
        sdk.open().use { runtime ->
            val context = runtime.createD3D12Context(sdk.com())
            assertFailsWith<IllegalStateException> { runtime.close() }
            Executors.newSingleThreadExecutor().use { executor ->
                executor.submit {
                    assertFailsWith<IllegalStateException> { context.isOptimalDriver() }
                    assertFailsWith<IllegalStateException> { context.close() }
                    assertFailsWith<IllegalStateException> { runtime.close() }
                }.get()
            }
            assertEquals(0, sdk.destroyCount)
            sdk.destroyCode = -6
            assertFailsWith<XessException> { context.close() }
            assertFailsWith<IllegalStateException> { runtime.close() }
            sdk.destroyCode = 0
            context.close()
            context.close()
            assertEquals(2, sdk.destroyCount)
            assertFailsWith<IllegalStateException> { context.isOptimalDriver() }
        }
    }

    @Test
    fun actualQueriesDefaultsStatusesAndScaleSetters() = XessStubs().use { sdk ->
        sdk.open().use { runtime ->
            runtime.createD3D12Context(sdk.com()).use { context ->
                sdk.driverCode = XessResult.WARNING_OLD_DRIVER.value
                assertFalse(context.isOptimalDriver())
                sdk.driverCode = XessResult.ERROR_UNSUPPORTED_DRIVER.value
                val failure = assertFailsWith<XessException> { context.isOptimalDriver() }
                assertEquals(-2, failure.code)
                assertEquals(XessBackend.D3D12, failure.backend)
                assertEquals(runtime.version(), context.intelXeFXVersion())
                assertEquals(XessProperties(17u, 0xfedcba9876543210uL, 0x12345678abcdefffuL), context.properties(318, 214))
                val size = context.optimalInputResolution(318, 214, XessQuality.QUALITY)
                assertEquals(XessResolution(159, 107), size.optimal)
                assertEquals(XessResolution(21, 19), size.minimum)
                assertEquals(XessResolution(301, 193), size.maximum)
                assertEquals(size.optimal, context.inputResolution(318, 214, XessQuality.QUALITY))
                context.forceLegacyScaleFactors(true)
                assertTrue(sdk.legacy)
                context.setJitterScale(1.5f, -2.5f)
                context.setVelocityScale(-3.5f, 4.5f)
                context.setExposureMultiplier(6.25f)
                context.setMaxResponsiveMaskValue(0.75f)
                assertEquals(XessScale(1.5f, -2.5f), context.jitterScale())
                assertEquals(XessScale(-3.5f, 4.5f), context.velocityScale())
                assertEquals(6.25f, context.exposureMultiplier())
                assertEquals(0.75f, context.maxResponsiveMaskValue())
                assertFailsWith<IllegalArgumentException> { context.setMaxResponsiveMaskValue(1.01f) }
                assertFalse(sdk.unexpectedOut)
            }
        }
    }

    @Test
    fun buildOrderAndExternalStorageMustAgreeWithInitialization() = XessStubs().use { sdk ->
        sdk.open().use { runtime ->
            val device = sdk.com()
            val library = sdk.com("ID3D12PipelineLibrary", device)
            val heap = sdk.com("ID3D12Heap", device)
            runtime.createD3D12Context(device).use { context ->
                assertFailsWith<IllegalStateException> { context.pipelinesReady() }
                assertFailsWith<IllegalStateException> { context.initParams() }
                context.buildPipelines(3, true, library)
                assertTrue(sdk.blocking)
                assertEquals(3, sdk.builtFlags)
                assertFailsWith<IllegalStateException> { context.buildPipelines() }
                sdk.pipelineCode = -9
                assertFalse(context.pipelinesReady())
                sdk.pipelineCode = -10
                assertEquals(-10, assertFailsWith<XessException> { context.pipelinesReady() }.code)
                sdk.pipelineCode = 0
                assertTrue(context.pipelinesReady())
                assertFailsWith<IllegalArgumentException> { context.initialize(312, 211, XessQuality.AA, 3) }
                assertFailsWith<IllegalArgumentException> {
                    context.initialize(312, 211, XessQuality.AA, 2, pipelineLibrary = library)
                }
                assertEquals(0, sdk.initCount)
                context.initialize(
                    312, 211, XessQuality.AA, 3, 7u, 8u, heap, 0x8000000012345678uL,
                    pipelineLibrary = library,
                )
                assertEquals(
                    XessSettings(312, 211, XessQuality.AA, 3, 7u, 8u, heap.address, 0x8000000012345678uL, 0, 0uL, library.address),
                    context.initParams(),
                )
                assertFailsWith<IllegalStateException> { context.pipelinesReady() }
                assertFailsWith<IllegalStateException> { context.buildPipelines() }
                context.initialize(358, 289, XessQuality.BALANCED)
                assertEquals(0, context.initParams().bufferHeapAddress)
                assertEquals(2, sdk.initCount)
                assertEquals(sdk.lookupCount, sdk.releaseCount)
                assertFalse(sdk.unexpectedOut)
            }
        }
    }

    @Test
    fun loggingCopiesMessagesAndReportsWorkerExceptionsAtTheManagedBoundary() = XessStubs().use { sdk ->
        sdk.open().use { runtime ->
            runtime.createD3D12Context(sdk.com()).use { context ->
                val messages = mutableListOf<String>()
                context.setLoggingCallback(XessLogLevel.DEBUG) { level, message -> messages.add("$level $message") }
                Executors.newSingleThreadExecutor().use { executor ->
                    executor.submit { sdk.log("XeSS ✓") }.get()
                    assertEquals(listOf("INFO XeSS ✓"), messages)
                    context.setLoggingCallback(XessLogLevel.WARNING) { _, _ -> error("listener failed") }
                    executor.submit { sdk.log("worker", XessLogLevel.ERROR) }.get()
                    assertEquals("listener failed", assertFailsWith<IllegalStateException> { context.isOptimalDriver() }.cause?.message)
                    context.setLoggingCallback(XessLogLevel.INFO, null)
                    executor.submit { sdk.log("ignored") }.get()
                    assertTrue(context.isOptimalDriver())
                    context.setLoggingCallback(XessLogLevel.DEBUG) { _, _ -> context.close() }
                    sdk.log("reentrant close")
                    assertFailsWith<IllegalStateException> { context.isOptimalDriver() }
                    assertEquals(0, sdk.destroyCount)
                }
            }
        }
    }

    @Test
    fun d3d12ChecksDeviceAndMaintainsBorrowedLifetimesThroughExecute() = XessStubs().use { sdk ->
        sdk.open().use { runtime ->
            val device = sdk.com()
            val command = sdk.com("ID3D12GraphicsCommandList", device)
            val color = sdk.com("ID3D12Resource", device)
            val velocity = sdk.com("ID3D12Resource", device)
            val depth = sdk.com("ID3D12Resource", device)
            val output = sdk.com("ID3D12Resource", device)
            val foreign = sdk.com("ID3D12Resource", sdk.com())
            val heap = sdk.com("ID3D12DescriptorHeap", device)
            val mask = sdk.com("ID3D12Resource", device)
            val exposure = sdk.com("ID3D12Resource", device)
            runtime.createD3D12Context(device).use { context ->
                fun draw() = context.execute(command, color, velocity, depth, output, 128, 67, -0.25f, 0.375f, false)
                assertFailsWith<IllegalStateException> { draw() }
                context.initialize(256, 134, XessQuality.QUALITY)
                assertFailsWith<IllegalArgumentException> {
                    context.execute(command, foreign, velocity, depth, output, 128, 67, 0f, 0f, true)
                }
                assertFailsWith<IllegalArgumentException> {
                    context.execute(command, color, velocity, null, output, 128, 67, 0f, 0f, true)
                }
                assertEquals(0, sdk.executeCount)
                assertEquals(0, draw())
                val frame = sdk.frameAddress
                val queries = sdk.lookupCount
                assertEquals(color.address, sdk.d3d.pColorTexture._address)
                assertEquals(output.address, sdk.d3d.pOutputTexture._address)
                assertEquals(0u, sdk.d3d.reserved0.x)
                assertEquals(1f, sdk.d3d.exposureScale)
                assertEquals(-0.25f, sdk.d3d.jitterOffsetX)
                assertEquals(67u, sdk.d3d.inputHeight)
                sdk.executeCode = -4
                assertEquals(-4, assertFailsWith<XessException> { draw() }.code)
                assertEquals(frame, sdk.frameAddress)
                assertEquals(queries, sdk.lookupCount)
                sdk.executeCode = 0
                val flags = XessInitFlag.EXTERNAL_DESCRIPTOR_HEAP.value or XessInitFlag.RESPONSIVE_PIXEL_MASK.value or
                    XessInitFlag.EXPOSURE_SCALE_TEXTURE.value
                context.initialize(256, 134, XessQuality.QUALITY, flags)
                assertFailsWith<IllegalArgumentException> { draw() }
                context.execute(
                    command, color, velocity, depth, output, 128, 67, 0f, 0f, true, 1.5f, exposure, mask,
                    XessOrigins(output = XessCoordinate(5u, 7u)), heap, 0x80104020u,
                )
                assertEquals(1u, sdk.d3d.resetHistory)
                assertEquals(7u, sdk.d3d.outputColorBase.y)
                assertEquals(heap.address, sdk.d3d.pDescriptorHeap._address)
                assertEquals(0x80104020u, sdk.d3d.descriptorHeapOffset)
                assertEquals(exposure.address, sdk.d3d.pExposureScaleTexture._address)
                assertEquals(mask.address, sdk.d3d.pResponsivePixelMaskTexture._address)
                assertEquals(sdk.lookupCount, sdk.releaseCount)
                context.initialize(256, 134, XessQuality.QUALITY)
                val owned = ComPtr.adopt(color.segment, color.type)
                owned.use { context.execute(command, it, velocity, depth, output, 128, 67, 0f, 0f, false) }
                assertFailsWith<IllegalStateException> {
                    context.execute(command, owned, velocity, depth, output, 128, 67, 0f, 0f, false)
                }
                assertEquals(0L, sdk.d3d.pDescriptorHeap._address)
                assertEquals(0u, sdk.d3d.descriptorHeapOffset)
                val changing = object : ComRef<IUnknown>(color.segment, color.type) {
                    var current = color.segment
                    override fun currentAddress(): MemorySegment = current
                }
                context.execute(command, changing, velocity, depth, output, 128, 67, 0f, 0f, false)
                changing.current = foreign.segment
                assertFailsWith<IllegalArgumentException> {
                    context.execute(command, changing, velocity, depth, output, 128, 67, 0f, 0f, false)
                }
                assertFalse(sdk.unexpectedOut)
            }
        }
    }
}
