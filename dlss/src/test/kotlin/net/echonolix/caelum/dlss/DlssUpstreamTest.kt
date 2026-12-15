package net.echonolix.caelum.dlss

import net.echonolix.caelum.CTypeName
import net.echonolix.caelum.dlss.consts.CDL_EXTENSION_NAME_SIZE
import net.echonolix.caelum.dlss.structs.*
import org.junit.jupiter.api.io.TempDir
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import kotlin.test.*

class DlssUpstreamTest {
    private val directory = Path.of(System.getProperty("caelum.dlss.native"))
    private val dll = directory.resolve("caelum_dlss_ngx.dll")
    private val generated = listOf(
        CdlProject, CdlExtensions, CdlRequirements, CdlVkDevice, CdlCapabilities, CdlSettings,
        CdlStats, CdlCreate, CdlFrame, CdlD3D12Images, CdlVkImage, CdlVkImages,
        CdlD3D12Denoise, CdlVkDenoise,
    ).associateBy { it.javaClass.simpleName }

    private data class Field(val name: String, val offset: Long, val size: Long, val alignment: Long, val type: String)
    private data class Record(val name: String, val size: Long, val alignment: Long, val data: ByteArray, val fields: List<Field>)

    private val report = Files.readAllLines(directory.resolve("abi.txt")).map { it.split(' ') }
    private val records = report.filter { it[0] == "STRUCT" }.map { row ->
        val fields = report.filter { it[0] == "FIELD" && it[1] == row[1] }.map {
            Field(it[2], it[3].toLong(), it[4].toLong(), it[5].toLong(), it[6].replace("struct_", "struct "))
        }
        Record(row[1], row[2].toLong(), row[3].toLong(), HexFormat.of().parseHex(row[4]), fields)
    }

    @Test
    fun libraryVersionsDescriptorsAndGuardedEntry() {
        DlssRuntime.load(dll).use { runtime ->
            val raw = runtime.raw
            // Exercise the lock path on the actual JVM, which may bundle a different MSVC runtime.
            // No invalid pointer is sent to an SDK function.
            Arena.ofConfined().use { scope ->
                val out = scope.allocate(CdlRequirements.layout).fill(0x55)
                val rejected = raw.d3d12Requirements(MemorySegment.NULL, MemorySegment.NULL, out)
                assertEquals(1, rejected.bridgeError)
                assertEquals(0u, rejected.ngxResult)
                assertTrue(raw.lastError().contains("identity"))
                assertTrue(out.toArray(JAVA_BYTE).all { it == 0.toByte() })
            }
            val signatures = report.filter { it[0] == "FUNCTION" }.associate {
                val result = when (it[2]) {
                    "I" -> JAVA_INT
                    "L" -> JAVA_LONG
                    "P" -> ADDRESS
                    else -> error("Unexpected return type $it")
                }
                it[1] to FunctionDescriptor.of(result, *Array(it[3].toInt()) { ADDRESS })
            }
            val symbols = Files.readAllLines(directory.resolve("symbols.txt")).toSet()
            fun verify(names: Set<String>, descriptors: Map<String, FunctionDescriptor>) {
                assertEquals(signatures.keys, names)
                assertEquals(signatures, descriptors)
            }
            verify(symbols, raw.descriptors)
            assertFailsWith<AssertionError> { verify(symbols - "cdl_create_vk", raw.descriptors) }
            val wrong = raw.descriptors + ("cdl_shutdown" to FunctionDescriptor.of(JAVA_LONG, JAVA_LONG))
            assertFailsWith<AssertionError> { verify(symbols, wrong) }
            val values = report.filter { it[0] == "VALUE" }.associate { it[1] to it[2].toUInt() }
            val expected = buildMap {
                put("ABI", raw.abiVersion.toUInt())
                put("API", raw.ngxVersion.toUInt())
                put("SDK", raw.sdkVersion.toUInt())
                put("EXTENSION_NAME_SIZE", CDL_EXTENSION_NAME_SIZE.toUInt())
                for (quality in DlssQuality.entries) put(quality.name, quality.value.toUInt())
                for (preset in DlssPreset.entries) put(preset.name, preset.value)
                for (kind in DlssFeatureKind.entries) put(kind.name, kind.value)
                for (preset in DlssdPreset.entries) put("RR_${preset.name}", preset.value)
                put("HDR", DlssFlags.HDR)
                put("MV_LOW_RES", DlssFlags.MV_LOW_RES)
                put("MV_JITTERED", DlssFlags.MV_JITTERED)
                put("DEPTH_INVERTED", DlssFlags.DEPTH_INVERTED)
                put("AUTO_EXPOSURE", DlssFlags.AUTO_EXPOSURE)
                put("ALPHA_UPSCALING", DlssFlags.ALPHA_UPSCALING)
                for (code in DlssNgxCode.entries) put(code.name, code.value)
                for (error in DlssBridgeError.entries) put("CDL_${error.name}", error.value.toUInt())
                put("SUPPORT_SUPPORTED", DlssSupport.SUPPORTED)
                put("SUPPORT_CHECK_NOT_PRESENT", DlssSupport.CHECK_NOT_PRESENT)
                put("SUPPORT_DRIVER_VERSION_UNSUPPORTED", DlssSupport.DRIVER_VERSION_UNSUPPORTED)
                put("SUPPORT_ADAPTER_UNSUPPORTED", DlssSupport.ADAPTER_UNSUPPORTED)
                put("SUPPORT_OS_VERSION_BELOW_MINIMUM_SUPPORTED", DlssSupport.OS_VERSION_BELOW_MINIMUM_SUPPORTED)
                put("SUPPORT_NOT_IMPLEMENTED", DlssSupport.NOT_IMPLEMENTED)
            }
            assertEquals(expected, values)
            val results = report.filter { it[0] == "RESULT" }
            assertTrue(results.any { it[1] == "1" && it[2] == "1" })
            for (row in results) assertEquals(row[2] == "1", DlssResult.ngxSucceeded(row[1].toUInt()))
        }
        DlssRuntime.load(dll).close()
    }

    private fun methods(record: Record) = Class.forName(generated.getValue(record.name).javaClass.name + "Kt").declaredMethods

    private fun verifyLayout(record: Record) {
        val type = generated.getValue(record.name)
        val layout = type.layout
        assertEquals(record.size, layout.byteSize(), record.name)
        assertEquals(record.alignment, layout.byteAlignment(), record.name)
        assertEquals(record.fields.map { it.name }, layout.memberLayouts().mapNotNull { it.name().orElse(null) }, record.name)
        val annotations = methods(record).filter { it.isAnnotationPresent(CTypeName::class.java) }
        for (field in record.fields) {
            val key = "${record.name}.${field.name}"
            val element = groupElement(field.name)
            assertEquals(field.offset, layout.byteOffset(element), key)
            assertEquals(field.size, layout.select(element).byteSize(), key)
            assertEquals(field.alignment, layout.select(element).byteAlignment(), key)
            val prefix = "get" + field.name.replaceFirstChar(Char::uppercase) + "-"
            val names = annotations.filter { it.name.startsWith(prefix) }.map { it.getAnnotation(CTypeName::class.java).name }
            assertEquals(listOf(field.type, field.type), names, key)
        }
    }

    @Test
    fun generatedLayoutsAndDeliberatelyWrongNativeReports() {
        assertEquals(generated.keys, records.map { it.name }.toSet())
        for (record in records) verifyLayout(record)
        val create = records.single { it.name == "CdlCreate" }
        val field = create.fields.single { it.name == "quality" }
        fun replace(item: Field) = create.copy(fields = create.fields.map { if (it === field) item else it })
        assertFailsWith<AssertionError> { verifyLayout(create.copy(fields = create.fields - field)) }
        assertFailsWith<AssertionError> { verifyLayout(replace(field.copy(offset = field.offset + 4))) }
        assertFailsWith<AssertionError> { verifyLayout(replace(field.copy(type = "uint32_t"))) }
        assertFailsWith<AssertionError> { verifyLayout(replace(field.copy(size = 8))) }
    }

    @Test
    fun allGettersAndSettersRoundTripTwoNativeElements(@TempDir temp: Path) {
        val file = temp.resolve("kotlin-fields.bin")
        Files.newOutputStream(file).use { stream ->
            for (record in records) Arena.ofConfined().use { scope ->
                verifyLayout(record)
                val native = scope.allocate(record.size * 2, record.alignment)
                native.copyFrom(MemorySegment.ofArray(record.data))
                val expected = scope.allocate(record.size * 2, record.alignment)
                for (i in record.data.indices) expected.set(JAVA_BYTE, i.toLong(), (record.data[i].toInt() xor 0x80).toByte())
                val written = scope.allocate(record.size * 2, record.alignment)
                val methods = methods(record)
                val element = methods.single { it.name.startsWith("elementAddress-") &&
                    it.parameterTypes.contentEquals(arrayOf(java.lang.Long.TYPE, java.lang.Long.TYPE)) }
                for (index in 0L..1L) {
                    val base = index * record.size
                    assertEquals(native.address() + base, element.invoke(null, native.address(), index))
                    for (field in record.fields) {
                        val suffix = field.name.replaceFirstChar(Char::uppercase) + "-"
                        val getters = methods.filter { it.name.startsWith("get$suffix") && !it.isSynthetic }
                        val setters = methods.filter { it.name.startsWith("set$suffix") && !it.isSynthetic }
                        val key = "${record.name}[$index].${field.name}"
                        assertEquals(2, getters.size, key)
                        assertEquals(2, setters.size, key)
                        val offset = base + field.offset
                        for (getter in getters) {
                            val actual = getter.invoke(null, native.address() + base)
                            assertEquals(value(field, native, offset), actual, key)
                        }
                        for (setter in setters) {
                            val destination = written.asSlice(offset, field.size)
                            destination.fill(0x7f)
                            setter.invoke(null, written.address() + base, value(field, expected, offset))
                            assertEquals(-1L, destination.mismatch(expected.asSlice(offset, field.size)), key)
                        }
                    }
                }
                stream.write(written.toArray(JAVA_BYTE))
            }
        }
        val probe = ProcessBuilder(directory.resolve("abi_probe.exe").toString(), file.fileName.toString())
            .directory(temp.toFile()).redirectErrorStream(true).start()
        val output = probe.inputStream.bufferedReader().readText()
        assertEquals(0, probe.waitFor(), output)
    }

    private fun value(field: Field, memory: MemorySegment, offset: Long): Any = when (field.type) {
        "uint8_t" -> memory.get(JAVA_BYTE, offset)
        "uint32_t", "int32_t" -> memory.get(JAVA_INT, offset)
        "float" -> memory.get(JAVA_FLOAT, offset)
        "char[256]", "struct CdlVkImage", "struct CdlD3D12Images", "struct CdlVkImages", "float[16]" -> memory.address() + offset
        "uint64_t", "void*", "uint16_t*", "char*" -> memory.get(JAVA_LONG, offset)
        else -> error("Unrecognized native field $field")
    }
}
