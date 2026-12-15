package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import org.junit.jupiter.api.Tag
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.*
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class RaySceneTest {
    private val size = Size(1920, 1080)
    private val frame = Frame(0, Configuration(size, Quality.QUALITY), size, Jitter(0f, 0f), View.OUTPUT, true)

    @Test
    fun onlyTheMovingTransformChangesAndUnusedBitsAreCleared() = Arena.ofConfined().use { arena ->
        val bytes = RayScene.INSTANCE_BUFFER_BYTES.toLong()
        val first = arena.allocate(bytes, 16).fill(-1)
        val moved = arena.allocate(bytes, 16).fill(0x55)
        RayScene.writeInstances(first, frame, 0x1000)
        RayScene.writeInstances(moved, frame.copy(id = 32), 0x1000)
        assertEquals(-1L, first.asSlice(0, 12 * 64L).mismatch(moved.asSlice(0, 12 * 64L)))
        for (i in 0..12) {
            val base = 64L * i
            assertEquals(i, first.get(JAVA_INT, base + 48) and 0xffffff)
            assertEquals(0xff.toByte(), first.get(JAVA_BYTE, base + 51))
            assertEquals(0, first.get(JAVA_INT, base + 52))
            assertEquals(0x1000L, first.get(JAVA_LONG, base + 56))
        }
        assertTrue(moved.get(JAVA_FLOAT, 12 * 64L + 12) > first.get(JAVA_FLOAT, 12 * 64L + 12))
        assertFailsWith<IllegalArgumentException> { RayScene.writeInstances(first.asSlice(0, bytes - 1), frame, 0x1000) }
        assertFailsWith<IllegalArgumentException> { RayScene.writeInstances(first, frame, 0) }
        val constants = RayScene.constants(frame.copy(id = 64), 128)
        assertEquals(16, constants.size)
        assertEquals(64, constants[14].toRawBits())
        assertEquals(128, constants[15].toRawBits())
    }

    @Test
    fun rejectDuplicateUpscalingAndUnsupportedDenoiserCombinations() {
        val raw = Options(Backend.D3D12, Mode.NATIVE, true, 1, size, Quality.QUALITY,
            null, null, true, View.OUTPUT, true, 1, ReactiveMask.OFF, null, ray = RayMode.RAW)
        val sr = raw.copy(ray = RayMode.FSR, mode = Mode.FSR)
        val rr = raw.copy(ray = RayMode.DLSSD, mode = Mode.DLSS)
        rr.copy(backend = Backend.VULKAN)
        assertFailsWith<IllegalArgumentException> { sr.copy(backend = Backend.VULKAN) }
        assertFailsWith<IllegalArgumentException> { rr.copy(mode = Mode.FSR) }
        assertFailsWith<IllegalArgumentException> { rr.copy(generation = Generation.DLSS, latency = Latency.REFLEX) }
        assertFailsWith<IllegalArgumentException> { raw.copy(mode = Mode.DLSS) }
        assertFailsWith<IllegalArgumentException> { raw.copy(referenceSamples = 1) }
    }

    @Test
    @Tag("ray-abi")
    fun compareWithIndependentDxrAndVulkanRecords() {
        val vk = environment("CAELUM_VULKAN_HEADERS")
        val um = environment("ProgramFiles(x86)").resolve("Windows Kits/10/Include/10.0.22621.0/um")
        assertEquals("f331fc8209888d4a6b24d23a6a7baef94d534491ecd3aa0493e4583e505578f0",
            sha256(vk.resolve("vulkan/vulkan_core.h")))
        assertEquals("82eb33195558e43cee6a254fb48c076d65fb55209be2eb6878573585aa7ae5c8", sha256(um.resolve("d3d12.h")))

        val root = Path.of("build", "ray-abi").toAbsolutePath().createDirectories()
        val exe = root.resolve("ray-instance.exe")
        val binary = root.resolve("instances.bin")
        fun run(vararg command: String) {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(0, process.waitFor(), output)
            root.resolve("compiler.log").appendText(command.joinToString(" ") + "\n$output\n")
        }
        root.resolve("compiler.log").writeText("")
        run("clang++.exe", "--version")
        run("clang++.exe", "--target=x86_64-pc-windows-msvc", "-std=c++20", "-isystem", um.toString(),
            "-I", vk.toString(), "src/test/cpp/ray_instance.cpp", "-o", exe.toString())
        run(exe.toString(), binary.toString())
        val records = binary.readBytes()
        assertEquals(128, records.size)
        Arena.ofConfined().use { arena ->
            val buffer = arena.allocate(RayScene.INSTANCE_BUFFER_BYTES.toLong(), 16).fill(-1)
            RayScene.writeInstances(buffer, frame, 0x8877665544332200uL.toLong())
            val packed = buffer.asSlice(12 * 64L, 64L).toArray(JAVA_BYTE)
            for (offset in listOf(0, 64)) {
                val expected = records.copyOfRange(offset, offset + 64)
                assertContentEquals(expected, packed)
                for (field in listOf(12, 48, 51, 52, 56, 63)) {
                    val broken = packed.copyOf()
                    broken[field] = (broken[field].toInt() xor 1).toByte()
                    assertFailsWith<AssertionError> { assertContentEquals(expected, broken) }
                }
            }
        }
    }
}
