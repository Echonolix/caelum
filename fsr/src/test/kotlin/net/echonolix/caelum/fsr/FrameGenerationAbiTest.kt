package net.echonolix.caelum.fsr

import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.nio.charset.StandardCharsets.UTF_16LE
import java.lang.foreign.ValueLayout.*
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

internal object FgUpstream {
    val out = Path.of("build/fg-abi").toAbsolutePath()
    val bin = Path.of(requireNotNull(System.getenv("CAELUM_FSR_SDK"))).resolve("Kits/FidelityFX/signedbin")

    init {
        val process = ProcessBuilder("py", "-3", "src/test/cpp/probe.py", "--frame-generation")
            .redirectErrorStream(true).start()
        val report = process.inputStream.bufferedReader().readText()
        println(report)
        check(process.waitFor() == 0) { report }
    }

    val rows = out.resolve("oracle.txt").readLines().map { it.split(' ') }
}

@Tag("framegeneration")
internal class FrameGenerationAbiTest {
    @Test
    fun layoutsAndTagsAgainstOriginalHeaders() {
        val verifier = LayoutVerifier("framegeneration.h")
        val rows = FgUpstream.rows
        verifier.checkLayout(rows)
        verifier.checkEnumsAndConstants(rows)
        val callbacks = rows.single { it.take(3) == listOf("field", "ffxQueryDescSwapchainReplacementFunctionsVK", "pOutDestroySwapchainFFXAPI") }
        assertFailsWith<AssertionError> { verifier.checkLayout(rows.filterNot { it === callbacks }) }
        for ((name, key, index, bad) in listOf(
            listOf("ffxDispatchDescFrameGenerationPrepareV2", "frameID", "4", "4"),
            listOf("ffxDispatchDescFrameGeneration", "outputs", "4", "48"),
            listOf("FfxVkSwapchainCreateInfoKHR", "oldSwapchain", "3", "92"),
            listOf("ffxConfigureDescFrameGeneration", "frameGenerationEnabled", "5", "uint"),
        )) {
            val copy = rows.map {
                if (it.take(3) == listOf("field", name, key)) it.toMutableList().apply { set(index.toInt(), bad) } else it
            }
            assertFailsWith<AssertionError> { verifier.checkLayout(copy) }
        }
    }

    @Test
    fun typedReplacementSignatures() {
        with(FsrGenerationDescriptors) {
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), DISPATCH_CALLBACK)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), PRESENT_CALLBACK)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG), WAIT_CALLBACK)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS), QUEUE_SUBMIT)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS), CREATE)
            assertEquals(FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS), DESTROY)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS), IMAGES)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS), ACQUIRE)
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), PRESENT)
            assertEquals(FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS, ADDRESS), HDR_METADATA)
            assertEquals(FunctionDescriptor.of(JAVA_LONG, ADDRESS), LAST_PRESENT_COUNT)
        }
    }

    @Test
    fun reopeningAnEffectCannotInvalidateAnActiveLoaderCache() = Arena.ofConfined().use { arena ->
        val kernel = SymbolLookup.libraryLookup("kernel32.dll", arena)
        val lookup = Linker.nativeLinker().downcallHandle(
            kernel.find("GetModuleHandleW").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS),
        )
        fun address(name: String): Long =
            (lookup.invokeExact(arena.allocateFrom(name, UTF_16LE)) as MemorySegment).address()

        for (api in FsrApi.entries) {
            val loader = FgUpstream.bin.resolve("amd_fidelityfx_loader_${api.suffix}.dll")
            val fg = "amd_fidelityfx_framegeneration_${api.suffix}.dll"
            val sr = "amd_fidelityfx_upscaler_${api.suffix}.dll"
            assertEquals(0L, address(fg))
            FsrRuntime.load(loader).use {
                val first = FsrFrameGeneration.load(loader).use { address(fg) }
                assertNotEquals(0L, first)
                // This was zero after changing quality while the SR owner was alive.
                // A subsequent ffxQuery could jump to a stale address in the unloaded DLL.
                assertEquals(first, address(fg))
                FsrFrameGeneration.load(loader).use { assertEquals(first, address(fg)) }
            }
            assertEquals(0L, address(fg))
            FsrFrameGeneration.load(loader).use {
                val first = FsrRuntime.load(loader).use { address(sr) }
                assertNotEquals(0L, first)
                assertEquals(first, address(sr))
            }
            assertEquals(0L, address(sr))
        }
    }

    @Test
    fun loaderAndEffectPairs() {
        val symbols = FgUpstream.rows.filter { it.first() == "exports" }
        assertEquals(4, symbols.size)
        val required = setOf("ffxConfigure", "ffxCreateContext", "ffxDestroyContext", "ffxDispatch", "ffxQuery")
        for (row in symbols) {
            assertEquals(required, row.drop(2).toSet())
            assertFailsWith<AssertionError> { assertEquals(required, row.drop(3).toSet()) }
        }
        for (api in FsrApi.entries) {
            val path = FgUpstream.bin.resolve("amd_fidelityfx_loader_" + api.suffix + ".dll")
            FsrFrameGeneration.load(path).use {
                assertEquals(api, it.api)
                assertEquals("amd_fidelityfx_framegeneration_" + api.suffix + ".dll", it.frameGenerationPath.name)
                println("Verified " + it.loaderPath.name + " and " + it.frameGenerationPath.name)
            }
        }
        val dir = Files.createTempDirectory(FgUpstream.out, "missing-effect-")
        val loader = dir.resolve("amd_fidelityfx_loader_vk.dll")
        val effect = dir.resolve("amd_fidelityfx_framegeneration_vk.dll")
        try {
            Files.copy(FgUpstream.bin.resolve(loader.fileName), loader)
            assertFailsWith<NoSuchFileException> { FsrFrameGeneration.load(loader) }
            Files.copy(FgUpstream.bin.resolve("amd_fidelityfx_loader_dx12.dll"), effect)
            assertFailsWith<IllegalArgumentException> { FsrFrameGeneration.load(loader) }
        } finally {
            effect.deleteIfExists()
            loader.deleteIfExists()
            dir.deleteIfExists()
        }
    }
}
