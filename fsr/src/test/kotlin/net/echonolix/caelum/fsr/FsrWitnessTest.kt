package net.echonolix.caelum.fsr

import net.echonolix.caelum.calloc
import net.echonolix.caelum.dxgi.com.ComInterface
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.dxgi.com.Guid
import net.echonolix.caelum.dxgi.com.IUnknown
import net.echonolix.caelum.fsr.enums.FfxApiConfigureUpscaleKey
import net.echonolix.caelum.fsr.structs.*
import net.echonolix.caelum.useAllocateScope
import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.*
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.concurrent.FutureTask
import kotlin.test.*

@Tag("upstream")
internal class FsrWitnessTest {
    private val first = 0x81234567u
    private val second = 0xfedcba98u
    private val selected = 0x80000000abcd1234uL
    private val render = FsrExtent(800, 450)
    private val display = FsrExtent(1600, 900)

    private fun witness(key: String, test: (FsrRuntime, SymbolLookup) -> Unit) {
        val path = Upstream.output.resolve("witness-$key.dll")
        val arena = Arena.ofConfined()
        val lookup = SymbolLookup.libraryLookup(path, arena)
        FsrRuntime(path, path, FsrApi.D3D12, arena, lookup).use { test(it, lookup) }
    }

    private fun sentinel(runtime: FsrRuntime, expected: UInt) {
        with(runtime.raw) {
            assertEquals(expected, ffxCreateContext(NULL, NULL))
            assertEquals(expected, ffxDestroyContext(NULL))
            assertEquals(expected, ffxQuery(NULL, NULL))
            assertEquals(expected, ffxConfigure(NULL, NULL))
            assertEquals(expected, ffxDispatch(NULL, NULL))
        }
    }

    @Test
    fun isolatedTablesInBothOrdersAndAfterClose() {
        for ((left, right) in listOf("a" to "b", "b" to "a")) {
            witness(left) { a, _ ->
                witness(right) { b, _ ->
                    sentinel(a, if (left == "a") first else second)
                    sentinel(b, if (right == "b") second else first)
                    a.close()
                    assertFailsWith<IllegalStateException> { a.raw.ffxQuery(NULL, NULL) }
                    sentinel(b, if (right == "b") second else first)
                }
            }
        }
    }

    @Test
    fun missingExportFailsBeforeUse() {
        witness("a") { _, lookup ->
            val missing = SymbolLookup { name ->
                if (name == "ffxDispatch") java.util.Optional.empty() else lookup.find(name)
            }
            val path = Upstream.output.resolve("witness-a.dll")
            Arena.ofConfined().use { arena ->
                val error = assertFailsWith<UnsatisfiedLinkError> { FsrRuntime(path, path, FsrApi.D3D12, arena, missing) }
                assertContains(error.message.orEmpty(), "ffxDispatch")
            }
        }
    }

    @Test
    fun missingOrIncorrectPairDoesNotLoad() {
        val dir = Files.createTempDirectory(Upstream.output, "dll-pair-")
        val loader = dir.resolve("amd_fidelityfx_loader_dx12.dll")
        val effect = dir.resolve("amd_fidelityfx_upscaler_dx12.dll")
        try {
            Files.copy(Upstream.kit.resolve("signedbin").resolve(loader.fileName), loader)
            assertFailsWith<NoSuchFileException> { FsrRuntime.load(loader) }
            Files.copy(Upstream.kit.resolve("signedbin/amd_fidelityfx_loader_vk.dll"), effect)
            assertFailsWith<IllegalArgumentException> { FsrRuntime.load(loader) }
        } finally {
            Files.deleteIfExists(effect)
            Files.deleteIfExists(loader)
            Files.deleteIfExists(dir)
        }
    }

    @Test
    fun cAndKotlinExchangeSecondDispatchAndHighBits() = witness("a") { _, lookup ->
        val linker = Linker.nativeLinker()
        val write = linker.downcallHandle(lookup.find("writeArray").orElseThrow(), FunctionDescriptor.ofVoid(ADDRESS))
        val read = linker.downcallHandle(lookup.find("readArray").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS))
        Arena.ofConfined().useAllocateScope {
            val records = calloc(FfxDispatchDescUpscale, 2L)
            val address = MemorySegment.ofAddress(records._address)
            records[0L].flags = 0xafff1234u
            write.invokeExact(address)
            val r = records[1L]
            assertEquals(0xfedcba9876543210uL, r.header.type)
            assertEquals(0x80214365u, r.color.description.width)
            assertEquals(0xafb12345u, r.output.description.height)
            assertEquals(0xc1f08279u, r.output.description.depth)
            assertEquals(0x87213456u, r.output.state)
            assertEquals(-0.375f, r.jitterOffset.y)
            assertEquals(1.toUByte(), r.enableSharpening)
            assertEquals(0.toUByte(), r.reset)
            assertEquals(741.5f, r.cameraFar)
            assertEquals(0x80706051u, r.flags)
            r.header.type = 0x89876543210fedcbuL
            r.color.description.size = 0xad019753u
            r.output.description.stride = 0xfab12345u
            r.output.description.alignment = 0xec960279u
            r.output.state = 0xb9634751u
            r.motionVectorScale.y = -2.25f
            r.enableSharpening = 0u
            r.reset = 1u
            r.viewSpaceToMetersFactor = 0.75f
            r.flags = 0x8a306052u
            assertEquals(1, read.invokeExact(address) as Int)
            r.flags = 0u
            assertEquals(0, read.invokeExact(address) as Int)
        }
    }

    private fun SymbolLookup.fake(index: Int, name: String): ComRef<IUnknown> {
        val function = Linker.nativeLinker().downcallHandle(find("witnessObject").orElseThrow(), FunctionDescriptor.of(ADDRESS, JAVA_INT))
        val type = ComInterface<IUnknown>(name, Guid.parse("00000000-0000-0000-C000-000000000046"), 15)
        return ComRef.borrow(function.invokeExact(index) as MemorySegment, type)
    }

    @Test
    fun versionsOwnershipCallbacksAndRecording() = witness("a") { runtime, lookup ->
        val device = lookup.fake(0, "ID3D12Device")
        val resource = lookup.fake(1, "ID3D12Resource")
        val wrong = lookup.fake(2, "ID3D12Resource")
        val command = lookup.fake(1, "ID3D12GraphicsCommandList")
        val backend = runtime.d3d12(device)
        val versions = backend.versions()
        assertEquals(FsrVersion(selected, "explicit"), versions[1])
        assertEquals(1.5f, backend.upscaleRatio(FsrQuality.QUALITY))
        assertEquals(2f, backend.upscaleRatio(FsrQuality.QUALITY, selected))
        assertEquals(render, backend.renderSize(display, FsrQuality.QUALITY, selected))
        assertFailsWith<IllegalArgumentException> { backend.create(render, display, versionId = 404uL) }
        val requirements = backend.resourceRequirements(selected)
        val memory = backend.gpuMemoryUsage(render, display, versionId = selected)
        assertEquals(FsrMemoryUsage(selected, 0xabcduL), memory)
        assertEquals(FsrResourceRequirements(7uL, 0x8000000000000038uL), requirements)
        val count = backend.jitterPhaseCount(800, 1600, selected)
        assertEquals(16, count)
        val jitter = backend.jitterOffset(4, count, selected)
        assertEquals(FsrJitter(0.25f, -0.375f), jitter)
        backend.create(render, display).use {
            assertEquals(versions[0], it.providerVersion)
        }

        Arena.ofShared().use { memoryArena ->
            var allocated: MemorySegment? = null
            var freed = false
            var message = ""
            val allocator = object : FsrAllocator {
                override fun allocate(size: ULong): MemorySegment = memoryArena.allocate(size.toLong(), 16).also { allocated = it }
                override fun deallocate(address: MemorySegment) {
                    assertEquals(allocated?.address(), address.address())
                    freed = true
                }
            }
            val context = backend.create(render, display, versionId = selected, allocator = allocator, onMessage = { type, text ->
                message = "$type/$text"
            })
            context.use {
                assertEquals("1/FSR 訊息", message)
                assertEquals(4096L, allocated?.byteSize())
                assertEquals(versions[1], context.providerVersion)
                assertEquals(requirements, context.resourceRequirements())
                assertEquals(memory, context.gpuMemoryUsage())
                assertEquals(2f, context.upscaleRatio(FsrQuality.QUALITY))
                assertEquals(render, context.renderSize(display))
                assertEquals(count, context.jitterPhaseCount(800, 1600))
                repeat(2) { assertEquals(jitter, context.jitterOffset(4, count)) }
                context.configure(FfxApiConfigureUpscaleKey.FFX_API_CONFIGURE_UPSCALE_KEY_FREACTIVENESSSCALE, 0.625f)
                assertFailsWith<IllegalStateException> { runtime.close() }
                val other = FutureTask { runCatching { context.gpuMemoryUsage() }.exceptionOrNull() }
                Thread.ofPlatform().start(other)
                assertIs<IllegalStateException>(other.get())
                assertFailsWith<IllegalArgumentException> { context.image(wrong) }
                val input = context.image(resource)
                val output = input.withState(2u)
                context.generateReactiveMask(command, FsrReactiveMask(input, input, output, render, 0.5f, 0.25f, 1f, 5u))

                fun frame(reset: Boolean, flags: UInt = 0u): FsrFrame {
                    val optional = input.takeIf { reset }
                    return FsrFrame(input, input, input, output, render, display, jitter, 17.5f, 0.125f,
                        4096f, 1.375f, reset, optional, optional, optional, enableSharpening = true,
                        sharpness = 0.75f, flags = flags)
                }
                context.dispatch(command, frame(true))
                context.dispatch(command, frame(false))
                val error = assertFailsWith<FsrException> { context.dispatch(command, frame(false, 0xaaaaaaaau)) }
                assertEquals(first, error.code)
                assertEquals(versions[1], error.provider)
            }
            assertTrue(freed)
            context.close()
            assertFailsWith<IllegalStateException> { context.resourceRequirements() }
        }
    }

    @Test
    fun typedCellsKeepTheCreatingTableAndCallbacks() = witness("a") { runtime, lookup ->
        witness("b") { other, _ ->
            val backend = runtime.d3d12(lookup.fake(0, "ID3D12Device"))
            val arena = Arena.ofConfined()
            val cell = runtime.raw.allocateContextCell(arena)
            assertNull(cell.value)
            arena.useAllocateScope {
                val root = FfxCreateContextDescUpscale.allocate(this) {
                    maxRenderSize.write(render)
                    maxUpscaleSize.write(display)
                }
                backend.link(root.header, this, null, false)
                assertEquals(0u, runtime.raw.ffxCreateContext(cell, root.header))
                assertNotNull(cell.value)
                val version = FfxQueryGetProviderVersion.allocate(this)
                assertFailsWith<IllegalArgumentException> { other.raw.ffxQuery(cell, version.header) }
                assertFailsWith<IllegalStateException> { runtime.close() }
                assertEquals(0u, runtime.raw.ffxQuery(cell, version.header))
                assertEquals(0x1020304050607080uL, version.versionId)
                assertEquals(0u, runtime.raw.ffxDestroyContext(cell))
                assertNull(cell.value)
                assertFailsWith<IllegalStateException> { runtime.raw.ffxDestroyContext(cell) }
            }
        }
    }

    @Test
    fun failedCreatesReleaseOnlyAcquiredContexts() = witness("b") { runtime, lookup ->
        val backend = runtime.d3d12(lookup.fake(0, "ID3D12Device"))
        val counter = Linker.nativeLinker().downcallHandle(lookup.find("witnessDestroys").orElseThrow(), FunctionDescriptor.of(JAVA_INT))
        val before = counter.invokeExact() as Int
        val returnedError = assertFailsWith<FsrException> { backend.create(render, display, 0x40000000u) }
        assertEquals(second, returnedError.code)
        assertFailsWith<IllegalStateException> { backend.create(render, display, 0x20000000u) }
        assertEquals(before, counter.invokeExact() as Int)
        assertEquals(7u, assertFailsWith<FsrException> { backend.create(render, display, 0x10000000u) }.code)
        assertEquals(before + 1, counter.invokeExact() as Int)
        val failure = assertFailsWith<IllegalStateException> {
            backend.create(render, display, onMessage = { _, _ -> error("handler failure") })
        }
        assertEquals("handler failure", failure.cause?.message)
        assertEquals(before + 2, counter.invokeExact() as Int)
        val reentrant = assertFailsWith<IllegalStateException> {
            backend.create(render, display, onMessage = { _, _ -> runtime.close() })
        }
        assertContains(reentrant.cause?.message.orEmpty(), "reenter")
        assertEquals(before + 3, counter.invokeExact() as Int)
    }
}
