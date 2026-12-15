package net.echonolix.caelum.fsr

import net.echonolix.caelum.vulkan.enums.VkAntiLagModeAMD.*
import net.echonolix.caelum.vulkan.enums.VkAntiLagStageAMD.*
import net.echonolix.caelum.vulkan.enums.VkStructureType.*
import net.echonolix.caelum.vulkan.structs.*
import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.PaddingLayout
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandles
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Optional
import java.util.concurrent.FutureTask
import kotlin.io.path.*
import kotlin.test.*

internal class AntiLagTest {
    @Test
    fun vulkanMarkersCarryTheSame64BitFrameAndModeAndCloseDisables() {
        val messages = mutableListOf<List<Any>>()
        val antiLag = FsrAntiLagVulkan { data ->
            assertEquals(ANTI_LAG_DATA_AMD, data.sType)
            val info = data.pPresentationInfo
            if (info._address == 0L) {
                messages += listOf<Any>(data.mode, data.maxFPS)
            } else {
                assertEquals(ANTI_LAG_PRESENTATION_INFO_AMD, info.sType)
                messages += listOf<Any>(data.mode, data.maxFPS, info.stage, info.frameIndex)
            }
        }
        val id = 0x1_0000_0001L
        assertFailsWith<IllegalArgumentException> { antiLag.present(0) }
        assertFailsWith<IllegalArgumentException> { antiLag.input(-1) }
        antiLag.input(id, true, 120u)
        assertFailsWith<IllegalStateException> { antiLag.input(id + 1) }
        assertFailsWith<IllegalArgumentException> { antiLag.present(1) }
        val wrongThread = FutureTask { runCatching { antiLag.present(id) }.exceptionOrNull() }
        Thread.ofPlatform().start(wrongThread)
        assertIs<IllegalStateException>(wrongThread.get())
        antiLag.present(id)
        assertFailsWith<IllegalArgumentException> { antiLag.present(id) }
        assertFailsWith<IllegalArgumentException> { antiLag.input(id) }
        antiLag.input(id + 1, false)
        antiLag.present(id + 1)
        antiLag.close()
        antiLag.close()
        assertFailsWith<IllegalStateException> { antiLag.input(id + 2) }
        assertEquals<List<List<Any>>>(listOf(
            listOf(ON_AMD, 120u, INPUT_AMD, id.toULong()),
            listOf(ON_AMD, 120u, PRESENT_AMD, id.toULong()),
            listOf(OFF_AMD, 0u, INPUT_AMD, (id + 1).toULong()),
            listOf(OFF_AMD, 0u, PRESENT_AMD, (id + 1).toULong()),
            listOf(OFF_AMD, 0u),
        ), messages)
    }

    @Test
    fun unfinishedPairIsReportedAndTheDeviceIsDisabled() {
        var disabled = false
        val antiLag = FsrAntiLagVulkan {
            disabled = it.mode == OFF_AMD && it.pPresentationInfo._address == 0L
        }
        antiLag.input(0)
        assertFailsWith<IllegalStateException> { antiLag.close() }
        assertTrue(disabled)
        antiLag.close()
    }

    @Test
    fun rejectsMissingSymbolAndIncompatibleBridgeBeforeCreatingAnyObjects() {
        assertFailsWith<NoSuchElementException> { AntiLagBridge { Optional.empty() } }
        Arena.ofConfined().use { arena ->
            val entry = Linker.nativeLinker().upcallStub(
                MethodHandles.constant(Int::class.javaPrimitiveType, 2), FunctionDescriptor.of(JAVA_INT), arena,
            )
            assertFailsWith<IllegalArgumentException> {
                AntiLagBridge { name ->
                    assertEquals("caelum_antilag2_abi", name)
                    Optional.of(entry)
                }
            }
        }
    }
}

@Tag("antilag")
internal class AntiLagAbiTest {
    private val out = Path.of("build/antilag").toAbsolutePath()

    @Test
    fun bridgeResolvesEveryExportAndRejectsInvalidCalls() {
        Arena.ofConfined().use { arena ->
            val calls = AntiLagBridge(SymbolLookup.libraryLookup(out.resolve("caelum_antilag2.dll"), arena))
            val cell = arena.allocate(ADDRESS)
            cell.set(ADDRESS, 0, MemorySegment.ofAddress(77))
            val none = MemorySegment.NULL
            val invalidArgument = 0x80070057u.toInt()
            assertEquals(invalidArgument, calls.create.invokeExact(none, cell) as Int)
            assertEquals(0L, cell.get(ADDRESS, 0).address())
            assertEquals(0x80004003u.toInt(), calls.create.invokeExact(none, none) as Int)
            assertEquals(invalidArgument, calls.update.invokeExact(none, 1, -1) as Int)
            assertEquals(invalidArgument, calls.end.invokeExact(none, none) as Int)
            assertEquals(invalidArgument, calls.detach.invokeExact(none) as Int)
            assertEquals(invalidArgument, calls.destroy.invokeExact(none, cell) as Int)
        }
    }

    private fun run(vararg args: String): String {
        val process = ProcessBuilder(*args).directory(out.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        return output
    }

    @Test
    fun originalSdkSignaturesAndVulkanLayouts() {
        val vk = Path.of(requireNotNull(System.getenv("CAELUM_VULKAN_HEADERS")))
        for (file in Path.of("vulkan.sha256").readLines()) {
            val (hash, relative) = file.split("  ")
            val bytes = vk.resolve(relative).readBytes()
            assertEquals(hash, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), relative)
        }
        val sdk = requireNotNull(System.getenv("CAELUM_ANTILAG_SDK"))
        val probe = Path.of("src/test/cpp/antilag.cpp").toAbsolutePath()
        println(run("clang++", "-m64", "-std=c++17", "-I$sdk", "-I$vk", probe.toString(), "-o", "probe.exe"))
        val rows = run(out.resolve("probe.exe").toString()).trim().lines().map { it.split(' ') }
        val types = listOf(VkPhysicalDeviceAntiLagFeaturesAMD, VkAntiLagDataAMD, VkAntiLagPresentationInfoAMD)
        fun compare(oracle: List<List<String>>) {
            for (type in types) {
                val name = type.javaClass.simpleName
                val record = oracle.single { it[0] == "record" && it[1] == name }
                assertEquals(record[2].toLong(), type.layout.byteSize(), name)
                assertEquals(record[3].toLong(), type.layout.byteAlignment(), name)
                assertEquals(record[4].toInt(), type.structType?.value, name)
                val fields = oracle.filter { it[0] == "field" && it[1] == name }
                assertEquals(fields.map { it[2] }, type.layout.memberLayouts()
                    .filterNot { it is PaddingLayout }.map { it.name().orElseThrow() })
                for (field in fields) {
                    val key = groupElement(field[2])
                    assertEquals(field[3].toLong(), type.layout.byteOffset(key))
                    assertEquals(field[4].toLong(), type.layout.select(key).byteSize())
                }
            }
            assertEquals(listOf(DRIVER_CONTROL_AMD.value, ON_AMD.value, OFF_AMD.value, INPUT_AMD.value, PRESENT_AMD.value),
                oracle.single { it[0] == "modes" }.drop(1).map(String::toInt))
        }
        compare(rows)
        assertFailsWith<AssertionError> {
            compare(rows.map { if (it.getOrNull(2) == "frameIndex") it.dropLast(1) + "4" else it })
        }
    }
}
