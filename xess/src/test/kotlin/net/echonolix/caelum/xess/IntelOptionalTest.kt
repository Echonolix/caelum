package net.echonolix.caelum.xess

import java.lang.foreign.MemorySegment
import java.nio.file.Path
import java.util.concurrent.Executors
import kotlin.test.*

class IntelOptionalTest {
    @Test
    fun optionalLibrariesLoadIndependentlyAndDoNotAdoptFailedHandles() {
        assertFailsWith<XessLoadException> { XellRuntime.load(Path.of("build/missing/libxell.dll")) }
        assertFailsWith<XessLoadException> { XefgRuntime.load(Path.of("build/missing/libxess_fg.dll")) }
        IntelOptionalStubs().use { sdk ->
            assertFailsWith<XessLoadException> { sdk.xell("xellSleep") }
            assertFailsWith<XessLoadException> { sdk.xefg("xefgSwapChainD3D12TagFrameResource") }
            sdk.xell().use { runtime ->
                assertEquals(3, runtime.version().minor)
                sdk.llCreateCode = -606
                assertEquals(-606, assertFailsWith<XellException> { runtime.createD3D12Context(sdk.device) }.code)
                Executors.newSingleThreadExecutor().use { pool ->
                    pool.submit { assertFailsWith<IllegalStateException> { runtime.version() } }.get()
                }
            }
            sdk.xefg().use { runtime ->
                assertEquals(1, runtime.version().patch)
                sdk.fgCreateCode = -707
                assertEquals(-707, assertFailsWith<XefgException> { runtime.createD3D12Context(sdk.device) }.code)
            }
            assertEquals(listOf("ll-create", "fg-create"), sdk.calls)
            assertTrue(sdk.unsetOut)
        }
    }

    @Test
    fun sleepMarkersAndHistoryFollowOneWrappingTimeline() {
        IntelOptionalStubs().use { sdk ->
            sdk.xell().use { runtime ->
                val ll = runtime.createD3D12Context(sdk.device)
                assertFailsWith<IllegalStateException> { runtime.close() }
                assertFailsWith<IllegalArgumentException> { ll.setSleepMode(true, -1) }
                assertFailsWith<IllegalArgumentException> { ll.setSleepMode(true, boost = true) }
                ll.setSleepMode(true, 16667)
                assertEquals(XellSleepMode(true, 16667, false), ll.sleepMode())
                assertFailsWith<IllegalStateException> { ll.marker(-1, XellMarker.SIMULATION_START) }
                ll.sleep(-1)
                assertFailsWith<IllegalStateException> { ll.marker(-1, XellMarker.INPUT_SAMPLE) }
                assertFailsWith<IllegalStateException> { ll.marker(0, XellMarker.SIMULATION_START) }
                assertFailsWith<IllegalArgumentException> { ll.marker(-1, XellMarker.MARKER_COUNT) }
                sdk.markerCode = -10
                assertEquals(-10, assertFailsWith<XellException> { ll.marker(-1, XellMarker.SIMULATION_START) }.code)
                sdk.markerCode = 0
                ll.marker(-1, XellMarker.SIMULATION_START)
                ll.marker(-1, XellMarker.INPUT_SAMPLE)
                assertFailsWith<IllegalStateException> { ll.marker(-1, XellMarker.INPUT_SAMPLE) }
                assertFailsWith<IllegalStateException> { ll.marker(-1, XellMarker.PRESENT_END) }
                ll.marker(-1, XellMarker.RENDERSUBMIT_START)
                ll.marker(-1, XellMarker.SIMULATION_END)
                ll.marker(-1, XellMarker.RENDERSUBMIT_END)
                ll.marker(-1, XellMarker.PRESENT_START)
                assertFailsWith<IllegalStateException> { ll.sleep(0) }
                ll.marker(-1, XellMarker.PRESENT_END)
                ll.checkFrameComplete()
                assertFailsWith<IllegalArgumentException> { ll.sleep(-1) }
                assertFailsWith<IllegalArgumentException> { ll.sleep(-2) }
                ll.sleep(0)
                assertEquals(listOf(-1, 0, 0, 6, 2, 1, 3, 4, 5, -1), sdk.events.map { it.second })
                val reports = ll.frameReports()
                assertEquals(64, reports.size)
                assertEquals(-1, reports.last().frameId)
                assertEquals(0xe001020304050607uL, reports.last().presentEndNs)
                ll.close()
                ll.close()
                assertFailsWith<IllegalStateException> { ll.sleepMode() }
                assertEquals(1, sdk.calls.count { it == "ll-destroy" })
            }
        }
    }

    @Test
    fun proxyKeepsXeLLAliveAndPreservesBothStatusCodes() {
        IntelOptionalStubs().use { sdk ->
            sdk.xell().use { llRuntime ->
                sdk.xefg().use { fgRuntime ->
                    val ll = llRuntime.createD3D12Context(sdk.device)
                    val fg = fgRuntime.createD3D12Context(sdk.device)
                    assertFailsWith<IllegalStateException> { fgRuntime.close() }
                    assertFailsWith<IllegalStateException> { fg.setEnabled(true) }
                    assertFailsWith<IllegalStateException> { fg.initializeFromDescription(sdk.desc, sdk.desc, sdk.queue, sdk.factory) }
                    llRuntime.createD3D12Context(sdk.other).use { wrong ->
                        assertFailsWith<IllegalArgumentException> { fg.setLatencyReduction(wrong) }
                    }
                    fg.setLatencyReduction(ll)
                    assertFailsWith<IllegalStateException> { fg.setLatencyReduction(ll) }
                    assertFailsWith<IllegalStateException> { ll.close() }
                    val flags = XefgInitFlag.XEFG_EXTERNAL_DESCRIPTOR_HEAP.value
                    val config = XefgInitOptions(
                        flags, 2, XefgUiMode.HUDLESS_UITEXTURE,
                        tempBufferHeap = sdk.heap, bufferHeapOffset = 0x8000000000000033uL,
                        tempTextureHeap = sdk.heap, textureHeapOffset = 0xff00000000000002uL, pipelineLibrary = sdk.cache,
                    )
                    assertEquals(3, fg.properties().maxSupportedInterpolations)
                    val props = fg.properties(1920, 1080, 28, config)
                    assertEquals(29u, props.requiredDescriptorCount)
                    assertEquals(0xffff0000aaaa3333uL, props.constantBufferSize)
                    fg.buildPipelines(flags, blocking = true, pipelineLibrary = sdk.cache)
                    assertEquals(1.toByte(), sdk.blocking)
                    assertEquals(flags, sdk.flags)
                    assertFalse(fg.pipelinesReady())
                    sdk.pipelineCode = -713
                    assertEquals(-713, assertFailsWith<XefgException> { fg.pipelinesReady() }.code)
                    sdk.pipelineCode = 0
                    assertTrue(fg.pipelinesReady())
                    assertFailsWith<IllegalArgumentException> {
                        fg.initializeFromDescription(sdk.desc, sdk.desc.asSlice(0, 4), sdk.queue, sdk.factory, config)
                    }
                    assertFailsWith<IllegalArgumentException> {
                        fg.initializeFromDescription(sdk.desc, sdk.desc, sdk.queue, sdk.factory, config.copy(flags = 0))
                    }
                    fg.initializeFromDescription(sdk.desc, sdk.desc, sdk.queue, sdk.factory, config)
                    val init = fg.initParams()
                    assertEquals(config.maxInterpolatedFrames, init.maxInterpolatedFrames)
                    assertEquals(config.uiMode, init.uiMode)
                    assertEquals(config.textureHeapOffset, init.textureHeapOffset)
                    assertEquals(config.bufferHeapOffset, init.bufferHeapOffset)
                    assertEquals(0L, init.applicationSwapChainAddress)
                    sdk.nullProxy = true
                    assertFailsWith<IllegalStateException> { fg.swapChain(sdk.proxy.type) }
                    sdk.nullProxy = false
                    sdk.fgProxyCode = -3
                    val before = sdk.releaseCount
                    assertFailsWith<XefgException> { fg.swapChain(sdk.proxy.type) }
                    assertEquals(before, sdk.releaseCount)
                    sdk.fgProxyCode = 0
                    fg.swapChain(sdk.proxy.type).use { proxy ->
                        assertEquals(sdk.proxy.segment.address(), proxy.segment.address())
                    }
                    assertEquals(before + 1, sdk.releaseCount)
                    assertTrue(sdk.unsetOut)
                    assertFailsWith<IllegalStateException> { fg.setEnabled(true) }
                    ll.setSleepMode(true)
                    fg.setEnabled(true)
                    assertFailsWith<IllegalStateException> { ll.setSleepMode(false) }
                    assertFailsWith<IllegalArgumentException> { fg.setNumInterpolatedFrames(3) }
                    fg.setNumInterpolatedFrames(2)
                    assertEquals(2, sdk.interpolated)
                    fg.setUiCompositionEnabled(true)
                    assertEquals(XefgUiCompositionState.ENABLED.value, sdk.composition)
                    assertFailsWith<IllegalArgumentException> { fg.setSceneChangeThreshold(Float.NaN) }
                    fg.setSceneChangeThreshold(0.625f)
                    fg.setDescriptorHeap(sdk.descriptors, 0xffff0000u)
                    assertEquals(0xffff0000u.toInt(), sdk.descriptorOffset)
                    fg.updateExternalHeapOnResize(sdk.heap, config.bufferHeapOffset, sdk.heap, config.textureHeapOffset)
                    assertEquals(config.textureHeapOffset.toLong(), sdk.textureOffset)
                    assertEquals(config.bufferHeapOffset.toLong(), sdk.bufferOffset)
                    checkFrame(sdk, ll, fg)
                    sdk.fgDestroyCode = -19
                    assertEquals(-19, assertFailsWith<XefgException> { fg.close() }.code)
                    assertFalse(sdk.enabled)
                    assertFailsWith<IllegalStateException> { ll.close() }
                    sdk.fgDestroyCode = 0
                    fg.close()
                    ll.close()
                    assertEquals(listOf("fg-enable-0", "fg-destroy", "fg-destroy", "ll-destroy"), sdk.calls.takeLast(4))
                }
            }
        }
    }

    private fun checkFrame(sdk: IntelOptionalStubs, ll: XellD3D12Context, fg: XefgD3D12Context) {
        val id = 22
        ll.sleep(id)
        ll.marker(id, XellMarker.SIMULATION_START)
        ll.marker(id, XellMarker.SIMULATION_END)
        ll.marker(id, XellMarker.RENDERSUBMIT_START)
        val depth = XefgResourceType.DEPTH
        assertFailsWith<IllegalStateException> { fg.tagFrameResource(23, depth, sdk.texture, 640, 480, 64) }
        assertFailsWith<IllegalArgumentException> { fg.tagFrameResource(id, depth, sdk.foreign, 640, 480, 64) }
        assertFailsWith<IllegalArgumentException> { fg.tagFrameResource(id, depth, null, 640, 480, 64) }
        assertFailsWith<IllegalArgumentException> {
            fg.tagFrameResource(id, depth, sdk.texture, 640, 480, 2048, validity = XefgResourceValidity.ONLY_NOW)
        }
        fg.tagFrameResource(id, depth, sdk.texture, 640, 480, 2048, sdk.list, XefgResourceValidity.ONLY_NOW)
        assertEquals(sdk.texture.segment.address(), sdk.resourceBits)
        assertEquals(sdk.list.segment.address(), sdk.listBits)
        assertEquals(2048, sdk.state)
        fg.tagFrameResource(id, XefgResourceType.MOTION_VECTOR, sdk.texture, 640, 480, 64)
        fg.tagFrameResource(id, XefgResourceType.HUDLESS_COLOR, sdk.texture, 1920, 1080, 64)
        val matrix = FloatArray(16) { it + 0.5f }
        assertFailsWith<IllegalArgumentException> {
            fg.tagFrameConstants(id, FloatArray(15), matrix, 0f, 0f, 1f, 1f, true)
        }
        fg.tagFrameConstants(id, matrix, matrix, -0.25f, 0.125f, 1f, -1f, true)
        assertEquals(15.5f, sdk.viewTail)
        assertEquals(0.5f, sdk.projectionStart)
        assertEquals(1u, sdk.reset)
        ll.marker(id, XellMarker.RENDERSUBMIT_END)
        assertFailsWith<IllegalStateException> { fg.setPresentId(id) }
        ll.marker(id, XellMarker.PRESENT_START)
        assertFailsWith<IllegalStateException> { fg.setPresentId(id) }
        fg.tagFrameResource(id, XefgResourceType.UI, sdk.texture, 1920, 1080, 64)
        fg.setPresentId(id)
        assertEquals(id, sdk.lastId)
        assertFailsWith<IllegalStateException> { fg.setPresentId(id) }
        ll.marker(id, XellMarker.PRESENT_END)
        ll.checkFrameComplete()
        assertEquals(XefgPresentStatus(2, -1122, true, 3), fg.lastPresentStatus())
    }

    @Test
    fun detachedProxyAndCallbacksKeepTheirDistinctOwnership() {
        IntelOptionalStubs().use { sdk ->
            sdk.xell().use { llRuntime ->
                sdk.xefg().use { fgRuntime ->
                    val ll = llRuntime.createD3D12Context(sdk.device)
                    val fg = fgRuntime.createD3D12Context(sdk.device)
                    fg.setLatencyReduction(ll)
                    assertFailsWith<IllegalArgumentException> { fg.initializeFromSwapChain(sdk.queue, MemorySegment.NULL) }
                    fg.initializeFromSwapChain(sdk.queue, sdk.proxy.segment)
                    assertEquals(sdk.proxy.segment.address(), fg.initParams().applicationSwapChainAddress)
                    assertFailsWith<IllegalStateException> { fg.setDescriptorHeap(sdk.descriptors) }
                    val messages = mutableListOf<Pair<XessLogLevel, String>>()
                    ll.setLoggingCallback(XellLogLevel.DEBUG) { level, text -> messages.add(level to text) }
                    fg.setLoggingCallback(XefgLogLevel.DEBUG) { level, text -> messages.add(level to text) }
                    Executors.newSingleThreadExecutor().use { it.submit { sdk.log() }.get() }
                    assertEquals(listOf(XellLogLevel.WARNING to "訊息", XefgLogLevel.ERROR to "訊息"), messages)
                    ll.setLoggingCallback(XellLogLevel.DEBUG, null)
                    ll.setSleepMode(true)
                    fg.setEnabled(true)
                    fg.setLoggingCallback(XefgLogLevel.ERROR) { _, _ -> error("callback failure") }
                    sdk.log()
                    val failure = assertFailsWith<IllegalStateException> { fg.close() }
                    assertEquals("callback failure", failure.cause?.message)
                    fg.close()
                    ll.close()
                    assertEquals(listOf("fg-enable-0", "fg-destroy", "ll-destroy"), sdk.calls.takeLast(3))
                }
            }
        }
    }

    @Test
    fun failedInitializationAndRuntimeDisableLeaveTheCorrectOwners() {
        IntelOptionalStubs().use { sdk ->
            sdk.xell().use { llRuntime ->
                sdk.xefg().use { fgRuntime ->
                    llRuntime.createD3D12Context(sdk.device).use { ll ->
                        fgRuntime.createD3D12Context(sdk.device).use { fg ->
                            fg.setLatencyReduction(ll)
                            sdk.fgInitCode = -2
                            assertFailsWith<XefgException> { fg.initializeFromSwapChain(sdk.queue, sdk.proxy.segment) }
                            assertFailsWith<IllegalStateException> { fg.initializeFromSwapChain(sdk.queue, sdk.proxy.segment) }
                        }
                        fgRuntime.createD3D12Context(sdk.device).use { fg ->
                            fg.setLatencyReduction(ll)
                            sdk.fgInitCode = 0
                            fg.initializeFromDescription(sdk.desc, sdk.desc, sdk.queue, sdk.factory)
                            ll.setSleepMode(true)
                            fg.setEnabled(true)
                            sdk.numFramesCode = -4
                            assertFailsWith<XefgException> { fg.setNumInterpolatedFrames(1) }
                            assertFailsWith<IllegalStateException> { ll.setSleepMode(false) }
                            sdk.numFramesCode = -12
                            assertFailsWith<XefgException> { fg.setNumInterpolatedFrames(1) }
                            ll.setSleepMode(false)
                        }
                    }
                }
            }
        }
    }
}
