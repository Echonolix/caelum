package net.echonolix.caelum.fsr

import net.echonolix.caelum.asAllocateScope
import net.echonolix.caelum.dxgi.com.ComInterface
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.dxgi.com.Guid
import net.echonolix.caelum.dxgi.com.IUnknown
import net.echonolix.caelum.fsr.enums.FfxApiConfigureDenoiserKey.*
import net.echonolix.caelum.fsr.structs.*
import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

internal class DenoiserTest {
    @Test
    fun embeddedVersionAndIndependentSignalDescriptor() {
        Arena.ofConfined().use { arena ->
            val scope = arena.asAllocateScope()
            val create = FfxCreateContextDescDenoiser.allocate(scope)
            assertEquals(FFX_DENOISER_VERSION, create.version)
            assertEquals(FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER, create.header.type)
            assertEquals(0u, create.checkerboardSignalFlags)
            val dispatch = FfxDispatchDescDenoiser.allocate(scope)
            val signal = FfxDispatchDescDenoiserIndirectSpecular.allocate(scope)
            chain(FsrApi.D3D12, listOf(dispatch.header, signal.header))
            assertEquals(FFX_API_DISPATCH_DESC_TYPE_DENOISER_INDIRECT_SPECULAR, dispatch.header.pNext.type)
            assertEquals(0u, signal.signal.checkerboardOrigin)
            dispatch.view.rows[3L].w = 13f
            assertEquals(13f, dispatch.view.rows[3L].w)
            assertEquals(0f, dispatch.projection.rows[0L].x)
        }
    }

    @Test
    fun rejectsIncompleteMatricesInvertedDepthAndReadWriteAliasing() {
        val owner = Any()
        val input = FsrResource(owner, 1, null, FsrResources.describeDX12(3, 10, 4uL, 4u, 1u, 1u, 4u), 4u)
        val output = FsrResource(owner, 2, null, input.description, 2u)
        fun frame(view: FloatArray = FloatArray(16), min: Float = 0f, target: FsrResource = output) =
            FsrDenoiserFrame(0u, FsrExtent(4, 4), input, target, input, input, input, input, input,
                view, FloatArray(16), min, 100f)
        assertFailsWith<IllegalArgumentException> { frame(view = FloatArray(15)) }
        assertFailsWith<IllegalArgumentException> { frame(min = 101f) }
        assertFailsWith<IllegalArgumentException> { frame(target = input.withState(2u)) }
        assertTrue(frame().nonEncodedAlbedo)
    }
}

private object DenoiserUpstream {
    val out = Path.of("build/denoiser-abi").toAbsolutePath()
    val bin = Path.of(requireNotNull(System.getenv("CAELUM_FSR_SDK"))).resolve("Kits/FidelityFX/signedbin")

    init {
        val builder = ProcessBuilder("py", "-3", "src/test/cpp/probe.py", "--denoiser").redirectErrorStream(true)
        builder.environment().remove("CAELUM_VULKAN_HEADERS")
        val external = builder.start()
        val report = external.inputStream.bufferedReader().readText()
        println(report)
        check(external.waitFor() == 0) { report }
    }
    val rows = out.resolve("oracle.txt").readLines().map { it.split(' ') }
}

@Tag("denoiser")
internal class DenoiserAbiTest {
    private val size = FsrExtent(640, 360)
    private val version = 0x8000000000000037uL

    @Test
    fun originalSdkRecordsEnumsAndDamagedCopies() {
        val rows = DenoiserUpstream.rows
        val verifier = LayoutVerifier("denoiser.h")
        verifier.checkLayout(rows)
        verifier.checkEnumsAndConstants(rows)
        for ((type, key, column, replacement) in listOf(
            listOf("FfxApiMatrix4x4", "rows", "4", "16"),
            listOf("ffxDispatchDescDenoiser", "frameIndex", "5", "int"),
            listOf("ffxConfigureDescDenoiserKeyValue", "count", "4", "4"),
            listOf("ffxDispatchDescDenoiserIndirectSpecular", "signal", "3", "8"),
        )) {
            val bad = rows.map {
                if (it.take(3) == listOf("field", type, key)) it.toMutableList().apply { set(column.toInt(), replacement) }
                else it
            }
            assertFailsWith<AssertionError> { verifier.checkLayout(bad) }
        }
        assertFailsWith<AssertionError> {
            verifier.checkLayout(rows.filterNot { it.take(3) == listOf("field", "ffxDispatchDescDenoiser", "specularAlbedo") })
        }
    }

    @Test
    fun realWindowsPairMissingEffectAndUnsupportedBackend() {
        val symbols = DenoiserUpstream.rows.filter { it.first() == "exports" }
        assertEquals(2, symbols.size)
        val required = setOf("ffxConfigure", "ffxCreateContext", "ffxDestroyContext", "ffxDispatch", "ffxQuery")
        for (row in symbols) {
            assertEquals(required, row.drop(2).toSet())
            assertFailsWith<AssertionError> { assertEquals(required, row.drop(3).toSet()) }
        }
        val path = DenoiserUpstream.bin.resolve("amd_fidelityfx_loader_dx12.dll")
        FsrDenoiser.load(path).use {
            assertEquals("amd_fidelityfx_denoiser_dx12.dll", it.denoiserPath.name)
            println("Verified " + it.loaderPath.name + " and " + it.denoiserPath.name)
        }
        val dir = Files.createTempDirectory(DenoiserUpstream.out, "invalid-pair-")
        val loader = dir.resolve(path.fileName)
        val vk = dir.resolve("amd_fidelityfx_loader_vk.dll")
        val fake = dir.resolve("amd_fidelityfx_denoiser_dx12.dll")
        try {
            Files.copy(path, loader)
            assertFailsWith<NoSuchFileException> { FsrDenoiser.load(loader) }
            fake.writeText("version https://git-lfs.github.com/spec/v1")
            assertFailsWith<IllegalArgumentException> { FsrDenoiser.load(loader) }
            vk.createFile()
            assertFailsWith<IllegalArgumentException> { FsrDenoiser.load(vk) }
        } finally {
            fake.deleteIfExists()
            vk.deleteIfExists()
            loader.deleteIfExists()
            dir.deleteIfExists()
        }
    }

    @Test
    fun indirectSpecularDispatchAgainstOriginalDeclarations() {
        val path = DenoiserUpstream.out.resolve("denoiser-witness.dll")
        val arena = Arena.ofConfined()
        val lookup = SymbolLookup.libraryLookup(path, arena)
        val linker = Linker.nativeLinker()
        fun bind(name: String, type: FunctionDescriptor) = linker.downcallHandle(lookup.find(name).orElseThrow(), type)
        val get = bind("witnessObject", FunctionDescriptor.of(ADDRESS, JAVA_INT))
        val control = bind("witnessMode", FunctionDescriptor.ofVoid(JAVA_INT))
        val count = bind("witnessCount", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
        fun setMode(value: Int) {
            control.invokeExact(value)
        }
        fun count(key: Int) = count.invokeExact(key) as Int
        fun com(index: Int, name: String): ComRef<IUnknown> {
            val type = ComInterface<IUnknown>(name, Guid.parse("00000000-0000-0000-C000-000000000046"), 15)
            return ComRef.borrow(get.invokeExact(index) as MemorySegment, type)
        }
        FsrDenoiser(FsrRuntime(path, path, FsrApi.D3D12, arena, lookup)).use { lib ->
            val backend = lib.d3d12(com(0, "ID3D12Device"))
            val command = com(1, "ID3D12GraphicsCommandList")
            fun create() = backend.createIndirectSpecular(size, 2u, version)
            setMode(1)
            assertTrue(backend.versions().isEmpty())
            assertEquals(4u, assertFailsWith<FsrException> { create() }.code)
            setMode(2)
            assertEquals(5u, assertFailsWith<FsrException> { create() }.code)
            assertEquals(0, count(0))
            setMode(3)
            assertFailsWith<IllegalStateException> { create() }
            assertEquals(1, count(0))
            setMode(0)
            assertEquals(version, backend.versions().single().id)
            assertFailsWith<IllegalArgumentException> { backend.createIndirectSpecular(size, 2u, 99uL) }
            assertFailsWith<IllegalArgumentException> { backend.createIndirectSpecular(size, 8u) }
            assertEquals(FsrMemoryUsage(0x100000013uL, 112uL), backend.gpuMemoryUsage(size, 2u, version))
            val context = create()
            context.use { c ->
                assertEquals("indirect specular", c.providerVersion.name)
                assertEquals(FsrMemoryUsage(0x8000000200000042uL, 112uL), c.gpuMemoryUsage())
                assertFailsWith<IllegalStateException> { lib.close() }
                assertEquals(0.125f, c.defaultValue(FFX_API_CONFIGURE_DENOISER_KEY_STABILITY_BIAS))
                assertEquals(0.25f..240f, c.defaultDebugDepthBounds())
                c.configure(FFX_API_CONFIGURE_DENOISER_KEY_STABILITY_BIAS, 0.75f)
                c.configureDebugDepthBounds(0.5f, 72f)
                assertFailsWith<IllegalArgumentException> {
                    c.defaultValue(FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS)
                }
                fun resource(index: Int) = c.image(com(index, "ID3D12Resource"), if (index == 3) 2u else 4u)
                assertFailsWith<IllegalArgumentException> { resource(10) }
                val output = resource(3)
                fun frame(i: UInt, target: FsrResource = output) = FsrDenoiserFrame(
                    0x80000008u + i, size, resource(2), target, resource(4), resource(5),
                    resource(6), resource(7), resource(8), FloatArray(16) { it.toFloat() }, FloatArray(16) { it + 16f },
                    0.1f, 500f, FsrJitter(0.5f, -0.25f), FsrVec3(1f, 0f, -9f), FsrVec3(1f, 1f, 0.8f),
                    reset = i == 0u, nonEncodedAlbedo = i == 0u,
                )
                assertFailsWith<IllegalArgumentException> { c.dispatch(command, frame(0u, resource(9))) }
                setMode(4)
                assertEquals(0x89abcdefu, assertFailsWith<FsrException> { c.dispatch(command, frame(0u)) }.code)
                assertEquals(0, count(1))
                setMode(0)
                c.dispatch(command, frame(0u))
                c.dispatch(command, frame(1u))
                assertEquals(2, count(1))
            }
            context.close()
            assertFailsWith<IllegalStateException> { context.gpuMemoryUsage() }
            assertEquals(2, count(0))
        }
    }
}
