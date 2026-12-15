package net.echonolix.caelum.dlss.streamline

import net.echonolix.caelum.CTypeName
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.DlssQuality
import net.echonolix.caelum.dlss.consts.CSL_REPORT_COUNT
import net.echonolix.caelum.dlss.consts.CSL_SDK_VERSION
import net.echonolix.caelum.dlss.handles.StreamlineSessionHandle
import net.echonolix.caelum.dlss.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class StreamlineUpstreamTest {
    private val directory = Path.of(System.getProperty("caelum.dlss.sl.native"))
    private val report = Files.readAllLines(directory.resolve("sl-abi.txt")).map { it.split(' ') }
    private val generated = listOf(
        CslConfig, CslDispatch, CslVersion, CslRequirements, CslFeatureVersion, CslReflexOptions, CslReflexReport,
        CslReflexState, CslCamera, CslFrame, CslDlssGOptions, CslDlssGState, CslDlssOptions, CslDlssSettings, CslConstants, CslTag,
    ).associateBy { it.javaClass.simpleName }

    @Test
    fun productionSymbolsAndRealBridge() {
        val exports = Files.readAllLines(directory.resolve("sl-interposer.txt")).toSet()
        val required = setOf(
            "slInit", "slShutdown", "slGetFeatureRequirements", "slGetFeatureVersion", "slIsFeatureSupported",
            "slIsFeatureLoaded", "slGetFeatureFunction", "slSetD3DDevice", "slUpgradeInterface", "slGetNativeInterface",
            "slGetNewFrameToken", "slSetConstants", "slSetTagForFrame", "slEvaluateFeature", "slFreeResources",
            "CreateDXGIFactory", "CreateDXGIFactory1", "CreateDXGIFactory2", "D3D12CreateDevice",
            "vkGetInstanceProcAddr", "vkGetDeviceProcAddr",
        )
        assertTrue(exports.containsAll(required), "Missing production exports ${required - exports}")
        assertFalse((exports - "vkGetInstanceProcAddr").containsAll(required))
        fun layout(c: Char): MemoryLayout = when (c) {
            'P' -> ADDRESS
            'I' -> JAVA_INT
            else -> error("Unhandled ABI carrier $c")
        }
        val signatures = report.filter { it[0] == "FUNCTION" }.associate { entry ->
            val types = entry[2]
            entry[1] to FunctionDescriptor.of(layout(types[0]), *Array(types.length - 1) { layout(types[it + 1]) })
        }
        val symbols = Files.readAllLines(directory.resolve("sl-symbols.txt")).toSet()
        Arena.ofConfined().use { scope ->
            val raw = StreamlineRaw(SymbolLookup.libraryLookup(directory.resolve("caelum_dlss_sl.dll"), scope))
            fun verify(actual: Set<String>, descriptors: Map<String, FunctionDescriptor>) {
                assertEquals(signatures.keys, actual)
                assertEquals(signatures, descriptors)
            }
            verify(symbols, raw.descriptors)
            assertFailsWith<AssertionError> { verify(symbols - "csl_tag", raw.descriptors) }
            assertFailsWith<AssertionError> {
                verify(symbols, raw.descriptors + ("csl_sleep" to FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG)))
            }
            assertEquals(SlCode.INVALID_ARGUMENT.value, raw.open(MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL))
            assertTrue(raw.lastError().contains("csl_open"))
            val foreign = StreamlineSessionHandle(scope.allocate(ADDRESS))
            assertEquals(SlCode.WRONG_OWNER.value, raw.shutdown(foreign))
            assertEquals(SlCode.WRONG_OWNER.value, raw.marker(foreign, MemorySegment.NULL, 0))
        }
    }

    @Test
    fun sdkConstants() {
        val oracle = report.filter { it[0] == "VALUE" }.associate { it[1] to it[2].toInt() }
        Arena.ofConfined().use { scope ->
            val actual = buildMap {
                for (item in SlFeature.entries) put("Feature.${item.name}", item.value)
                for (item in SlReflexMode.entries) put("ReflexMode.${item.name}", item.value)
                for (item in SlHotKey.entries) put("HotKey.${item.name}", item.value)
                for (item in SlMarker.entries) put("Marker.${item.name}", item.value)
                for (item in SlDlssGMode.entries) put("DlssGMode.${item.name}", item.value)
                for (item in SlQueueParallelism.entries) put("QueueParallelism.${item.name}", item.value)
                for (item in SlDlssPreset.entries) put("DlssPreset.${item.name}", item.value)
                for (item in SlBuffer.entries) put("Buffer.${item.name}", item.value)
                for (item in SlLifecycle.entries) put("Lifecycle.${item.name}", item.value)
                put("DlssGFlags.SHOW_ONLY_INTERPOLATED_FRAME", SlDlssGFlags.SHOW_ONLY_INTERPOLATED_FRAME)
                put("DlssGFlags.DYNAMIC_RESOLUTION_ENABLED", SlDlssGFlags.DYNAMIC_RESOLUTION_ENABLED)
                put("DlssGFlags.REQUEST_VRAM_ESTIMATE", SlDlssGFlags.REQUEST_VRAM_ESTIMATE)
                put("DlssGFlags.RETAIN_RESOURCES_WHEN_OFF", SlDlssGFlags.RETAIN_RESOURCES_WHEN_OFF)
                put("DlssGFlags.ENABLE_FULLSCREEN_MENU_DETECTION", SlDlssGFlags.ENABLE_FULLSCREEN_MENU_DETECTION)
                put("DlssGStatus.OK", SlDlssGStatus.OK)
                put("DlssGStatus.RESOLUTION_TOO_LOW", SlDlssGStatus.RESOLUTION_TOO_LOW)
                put("DlssGStatus.REFLEX_NOT_DETECTED", SlDlssGStatus.REFLEX_NOT_DETECTED)
                put("DlssGStatus.HDR_FORMAT_NOT_SUPPORTED", SlDlssGStatus.HDR_FORMAT_NOT_SUPPORTED)
                put("DlssGStatus.COMMON_CONSTANTS_INVALID", SlDlssGStatus.COMMON_CONSTANTS_INVALID)
                put("DlssGStatus.BACK_BUFFER_INDEX_NOT_QUERIED", SlDlssGStatus.BACK_BUFFER_INDEX_NOT_QUERIED)
                for (quality in DlssQuality.entries + null) {
                    val data = SlDlssOptions(quality, 1920, 1080).write(scope)
                    put("Quality.${quality?.name ?: "OFF"}", NPointer<CslDlssOptions>(data.address()).mode.toInt())
                }
                for (item in SlCode.entries) put("Code.${item.name}", item.value)
                put("ReportCount", CSL_REPORT_COUNT)
                put("SdkVersion", CSL_SDK_VERSION)
            }
            assertEquals(oracle, actual)
        }
    }

    private data class Field(val name: String, val offset: Long, val size: Long, val alignment: Long, val type: String)
    private fun fields(name: String) = report.filter { it[0] == "FIELD" && it[1] == name }.map { row ->
        Field(row[2], row[3].toLong(), row[4].toLong(), row[5].toLong(), row[6].replace("struct_", "struct "))
    }

    private fun verify(name: String, fields: List<Field>) {
        val descriptor = generated.getValue(name)
        val layout = descriptor.layout
        val row = report.single { it[0] == "STRUCT" && it[1] == name }
        assertEquals(row[2].toLong(), layout.byteSize(), name)
        assertEquals(row[3].toLong(), layout.byteAlignment(), name)
        assertEquals(fields.map { it.name }, layout.memberLayouts().mapNotNull { it.name().orElse(null) }, name)
        val methods = Class.forName(descriptor.javaClass.name + "Kt").declaredMethods
        val accessors = methods.filterNot { it.isSynthetic }
        Arena.ofConfined().use { scope ->
            val source = scope.allocate(layout, 2)
            val target = scope.allocate(layout, 2)
            for (i in 0L until source.byteSize()) source.set(JAVA_BYTE, i, (128 + (i * 37 + 7) % 113).toByte())
            for ((field, offset, size, alignment, type) in fields) {
                val key = "$name.$field"
                val element = groupElement(field)
                assertEquals(offset, layout.byteOffset(element), key)
                assertEquals(size, layout.select(element).byteSize(), key)
                assertEquals(alignment, layout.select(element).byteAlignment(), key)
                val suffix = field.replaceFirstChar(Char::uppercase) + "-"
                val getters = accessors.filter { it.name.startsWith("get$suffix") }
                val setters = accessors.filter { it.name.startsWith("set$suffix") }
                val types = methods.filter { it.name.startsWith("get$suffix") }.mapNotNull { it.getAnnotation(CTypeName::class.java)?.name }
                assertEquals(listOf(type, type), types, key)
                assertEquals(2, getters.size, key)
                assertEquals(2, setters.size, key)
                for (index in 0L..1L) {
                    val base = index * row[2].toLong()
                    val start = base + offset
                    val value: Any = when (type) {
                        "uint32_t", "int32_t" -> source.get(JAVA_INT, start)
                        "float" -> source.get(JAVA_FLOAT, start)
                        "float[16]", "float[3]", "struct CslVersion" -> source.address() + start
                        "uint64_t", "void*", "uint32_t*", "uint16_t*", "char*", "char**" -> source.get(JAVA_LONG, start)
                        else -> error("Unrecognized C field type $type")
                    }
                    for (getter in getters) assertEquals(value, getter.invoke(null, source.address() + base), key)
                    for (setter in setters) {
                        target.fill(0)
                        setter.invoke(null, target.address() + base, value)
                        assertEquals(-1L, source.asSlice(start, size).mismatch(target.asSlice(start, size)), key)
                        if (start > 0) assertEquals(0, target.get(JAVA_BYTE, start - 1).toInt(), key)
                        if (start + size < target.byteSize()) assertEquals(0, target.get(JAVA_BYTE, start + size).toInt(), key)
                    }
                }
            }
        }
    }

    @Test
    fun everyNativeFieldAndAccessorIncludingNegativeCases() {
        assertEquals(generated.keys, report.filter { it[0] == "STRUCT" }.map { it[1] }.toSet())
        for (name in generated.keys) verify(name, fields(name))
        val name = "CslDlssGState"
        val valid = fields(name)
        val error = valid.single { it.name == "lastApiError" }
        assertFailsWith<AssertionError> { verify(name, valid - error) }
        for (bad in listOf(error.copy(type = "uint32_t"), error.copy(size = 8), error.copy(offset = error.offset + 4))) {
            assertFailsWith<AssertionError> { verify(name, valid.map { if (it === error) bad else it }) }
        }
    }
}
