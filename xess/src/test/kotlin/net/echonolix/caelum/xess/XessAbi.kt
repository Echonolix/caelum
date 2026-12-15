package net.echonolix.caelum.xess

import net.echonolix.caelum.CTypeName
import net.echonolix.caelum.NStruct
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.GroupLayout
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.HexFormat
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val srRecords = mapOf(
    "xess_version_t" to XessVersionInfo,
    "xess_2d_t" to Xess2D,
    "xess_properties_t" to XessPropertiesInfo,
    "VkImageSubresourceRange" to XessVkSubresourceRange,
    "xess_vk_image_view_info" to XessVkImageViewInfo,
    "xess_d3d12_init_params_t" to XessD3D12InitParams,
    "xess_vk_init_params_t" to XessVkInitParams,
    "xess_d3d12_execute_params_t" to XessD3D12ExecuteParams,
    "xess_vk_execute_params_t" to XessVkExecuteParams,
)

private val srEnumerators = buildMap {
    XessQuality.entries.forEach { put("XESS_QUALITY_SETTING_" + it.name, it.value) }
    XessInitFlag.entries.forEach { put("XESS_INIT_FLAG_" + it.name, it.value) }
    XessResult.entries.forEach { put("XESS_RESULT_" + it.name, it.value) }
    XessLogLevel.entries.forEach { put("XESS_LOGGING_LEVEL_" + it.name, it.value) }
}

internal enum class IntelApi(
    val probe: String, val dll: String, val astFilter: String,
    val records: Map<String, NStruct.Impl<*>>, val enumerators: Map<String, Int>,
    val functions: Map<String, FunctionDescriptor>, val raw: Class<*>, val callback: FunctionDescriptor,
) {
    SR(
        "abi", "libxess.dll", "xess", srRecords, srEnumerators,
        XessFunction.entries.associate { it.name to it.descriptor }, XessRaw::class.java, XessRaw.LOG_CALLBACK_DESCRIPTOR,
    ),
    XELL(
        "xell", "libxell.dll", "xell",
        mapOf(
            "xell_version_t" to XessVersionInfo,
            "xell_sleep_params_t" to XellSleepParams,
            "xell_frame_report_t" to XellFrameReportInfo,
        ),
        buildMap {
            XellResult.entries.forEach { put(it.name, it.value) }
            XellMarker.entries.forEach { put("XELL_" + it.name, it.value) }
            XellLogLevel.entries.forEach { put("XELL_LOGGING_LEVEL_" + it.name, it.value) }
        },
        XellFunction.entries.associate { it.name to it.descriptor }, XellRaw::class.java, XellRaw.LOG_CALLBACK_DESCRIPTOR,
    ),
    XEFG(
        "xefg", "libxess_fg.dll", "xefg",
        mapOf(
            "xefg_swapchain_version_t" to XessVersionInfo,
            "xefg_swapchain_2d_t" to Xess2D,
            "xefg_swapchain_frame_constant_data_t" to XefgFrameConstantData,
            "xefg_swapchain_properties_t" to XefgPropertiesInfo,
            "xefg_swapchain_present_status_t" to XefgPresentStatusInfo,
            "xefg_swapchain_d3d12_init_params_t" to XefgD3D12InitParams,
            "xefg_swapchain_d3d12_resource_data_t" to XefgD3D12ResourceData,
        ),
        buildMap {
            XefgResult.entries.forEach { put(it.name, it.value) }
            XefgLogLevel.entries.forEach { put("XEFG_SWAPCHAIN_LOGGING_LEVEL_" + it.name, it.value) }
            XefgInitFlag.entries.forEach { put("XEFG_SWAPCHAIN_INIT_FLAG_" + it.name.removePrefix("XEFG_"), it.value) }
            XefgResourceType.entries.forEach { put("XEFG_SWAPCHAIN_RES_" + it.name.removePrefix("RES_"), it.value) }
            XefgResourceValidity.entries.forEach { put("XEFG_SWAPCHAIN_RV_" + it.name.removePrefix("RV_"), it.value) }
            XefgUiMode.entries.forEach { put("XEFG_SWAPCHAIN_UI_MODE_" + it.name.removePrefix("UI_"), it.value) }
            XefgUiCompositionState.entries.forEach { put("XEFG_SWAPCHAIN_UI_COMPOSITION_STATE_" + it.name, it.value) }
        },
        XefgFunction.entries.associate { it.name to it.descriptor }, XefgRaw::class.java, XefgRaw.LOG_CALLBACK_DESCRIPTOR,
    )
}

private fun IntelApi.projection(type: String): String = when (type) {
    "VkImageView", "VkImage", "VkDeviceMemory", "VkPipelineCache" -> type + "_T*"
    "VkFormat", "D3D12_RESOURCE_STATES" -> "int32_t"
    "xess_quality_settings_t" -> "enum XessQuality"
    "xefg_swapchain_result_t" -> "enum XefgResult"
    "xefg_swapchain_resource_type_t" -> "enum XefgResourceType"
    "xefg_swapchain_resource_validity_t" -> "enum XefgResourceValidity"
    "xefg_swapchain_ui_mode_t" -> "enum XefgUiMode"
    in records -> "struct " + records.getValue(type).javaClass.simpleName
    else -> type
}

private data class NativeField(
    val name: String, val offset: Long, val size: Long, val type: String,
    val source: ByteArray, val expected: ByteArray,
) {
    private val isName = name.startsWith("is") && name.getOrNull(2)?.isUpperCase() == true
    private val suffix = if (isName) name.drop(2) else name.replaceFirstChar { it.uppercaseChar() }
    val getter = if (isName) "$name-" else "get$suffix-"
    val setter = "set$suffix-"
}

private data class NativeRecord(
    val name: String, val size: Long, val alignment: Long, val fields: MutableList<NativeField> = mutableListOf(),
)

/** Independent inputs are the compiled Intel headers and the Clang declaration list. */
internal class XessAbi(report: String, private val api: IntelApi) {
    private val records = api.records
    private val native = linkedMapOf<String, NativeRecord>()
    private val symbols = linkedMapOf<String, String>()
    private val constants = linkedMapOf<String, Int>()

    init {
        val hex = HexFormat.of()
        for (line in report.lineSequence().filter { it.isNotBlank() }) {
            val p = line.split(' ')
            val name = p[1]
            when (p[0]) {
                "R" -> check(native.put(name, NativeRecord(name, p[2].toLong(), p[3].toLong())) == null)
                "F" -> native.values.last().fields.add(
                    NativeField(name, p[2].toLong(), p[3].toLong(), p[4], hex.parseHex(p[5]), hex.parseHex(p[6])),
                )
                "S" -> check(symbols.put(name, p[2]) == null)
                "E" -> check(constants.put(name, p[2].toInt()) == null)
                else -> error("Unexpected native probe line $line")
            }
        }
    }

    fun checkDeclarations(ast: String) {
        val fields = mutableMapOf<String, MutableList<String>>()
        val functions = mutableSetOf<String>()
        val values = mutableSetOf<String>()
        var name = ""
        for (line in ast.lineSequence()) {
            when {
                line.startsWith("Dumping ") -> name = line.removePrefix("Dumping ").removeSuffix(":").removePrefix("_")
                line.startsWith("CXXRecordDecl ") && line.endsWith(" definition") -> fields[name] = mutableListOf()
                line.drop(2).startsWith("FieldDecl ") -> fields.getValue(name).add(line.substringBefore(" '").substringAfterLast(' '))
                line.drop(2).startsWith("EnumConstantDecl ") -> values += line.substringBefore(" '").substringAfterLast(' ')
                line.startsWith("FunctionDecl ") -> functions += name
            }
        }
        if (api == IntelApi.XELL) {
            assertEquals(
                listOf("minimumIntervalUs", "bLowLatencyMode", "bLowLatencyBoost", "reserved"),
                fields.getValue("xell_sleep_params_t").toList(), "Original XeLL bitfields",
            )
            // The native probe separately checks all three masks before emitting the combined word.
            fields["xell_sleep_params_t"] = mutableListOf("minimumIntervalUs", "modeBits")
        }
        assertEquals(native.mapValues { (_, record) -> record.fields.map { it.name } }, fields, "Clang record fields")
        assertEquals(constants.keys, values, "Clang enumerator set")
        assertEquals(symbols.keys, functions, "Clang function set")
    }

    fun checkBinding() {
        assertEquals(records.keys, native.keys, "Complete $api record set")
        assertEquals(api.enumerators, constants, "SDK enum and flag bit patterns")
        assertEquals(api.functions.keys, symbols.keys, "Complete $api symbol set")
        for ((name, record) in native) {
            val model = records.getValue(name)
            val layout = model.layout as GroupLayout
            assertEquals(record.size, layout.byteSize(), "sizeof($name)")
            assertEquals(record.alignment, layout.byteAlignment(), "alignof($name)")
            val names = layout.memberLayouts().mapNotNull { it.name().orElse(null) }
            assertEquals(record.fields.map { it.name }, names, "$name fields in declaration order")
            val methods = accessors(model)
            for (field in record.fields) {
                val key = "$name.${field.name}"
                val path = groupElement(field.name)
                assertEquals(field.offset, layout.byteOffset(path), "$key offset")
                assertEquals(field.size, layout.select(path).byteSize(), "$key width")
                val annotations = methods.filter { it.name.startsWith(field.getter) }
                    .mapNotNull { it.getAnnotation(CTypeName::class.java)?.name }
                // Generated NPointer and NValue accessors both retain the source type.
                assertEquals(List(2) { api.projection(field.type) }, annotations, "$key source types")
            }
        }
        for ((name, function) in api.functions) {
            val types = symbols.getValue(name).map {
                when (it) {
                    'p' -> ADDRESS
                    'b' -> JAVA_BOOLEAN
                    'c' -> JAVA_BYTE
                    'q' -> JAVA_LONG
                    'i', 'u' -> JAVA_INT
                    'f' -> JAVA_FLOAT
                    else -> error("Unexpected native type $it")
                }
            }
            val descriptor = FunctionDescriptor.of(types.first(), *types.drop(1).toTypedArray())
            assertEquals(descriptor, function, name)
            val method = api.raw.getMethod(name, *descriptor.toMethodType().parameterArray())
            assertEquals(Int::class.javaPrimitiveType, method.returnType, name)
        }
        if (api == IntelApi.XEFG) {
            assertEquals(UInt.MAX_VALUE, XefgRaw.USE_MAX_SUPPORTED_INTERPOLATED_FRAMES.toUInt())
            assertEquals(FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS), api.callback)
        } else {
            assertEquals(FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT), api.callback)
        }
    }

    /** Exercise both generated value and pointer accessors at the second array element, including aggregate copies. */
    fun roundTrip(source: ByteArray): ByteArray = Arena.ofConfined().use { arena ->
        val fromC = arena.allocate(source.size.toLong(), 8).copyFrom(MemorySegment.ofArray(source))
        val toC = arena.allocate(source.size.toLong(), 8)
        var cursor = 0L
        for ((name, record) in native) {
            val methods = accessors(records.getValue(name))
            val stride = methods.single { it.name.startsWith("elementAddress-") }
            val read = stride.invoke(null, fromC.address() + cursor, 1L) as Long
            val write = stride.invoke(null, toC.address() + cursor, 1L) as Long
            assertEquals(fromC.address() + cursor + record.size, read, "$name stride")
            for (field in record.fields) {
                val key = "$name.${field.name}"
                val getters = methods.filter { it.name.startsWith(field.getter) && it.returnType != Void.TYPE }
                val setters = methods.filter { it.name.startsWith(field.setter) }
                assertEquals(2, getters.size, "$key getters")
                assertEquals(2, setters.size, "$key setters")
                for (getter in getters) {
                    val actual = getter.invoke(null, read)
                    if (field.type in records || field.type == "float[16]") {
                        assertEquals(read + field.offset, actual, "$key nested address")
                    } else {
                        assertEquals(field.value(field.source), actual, "$key C++ to Kotlin")
                    }
                }
                val target = toC.asSlice(cursor + record.size + field.offset, field.size)
                val expected = if (field.type in records || field.type == "float[16]") {
                    arena.allocate(field.size, 8).copyFrom(MemorySegment.ofArray(field.expected)).address()
                } else {
                    field.value(field.expected)
                }
                for (setter in setters) {
                    target.fill(0)
                    setter.invoke(null, write, expected)
                    assertContentEquals(field.expected, target.toArray(JAVA_BYTE), "$key Kotlin to C++")
                }
            }
            cursor += record.size * 2
        }
        assertEquals(source.size.toLong(), cursor)
        toC.toArray(JAVA_BYTE)
    }

    fun checkExports(exports: Set<String>) {
        val missing = symbols.keys - exports
        assertTrue(missing.isEmpty(), "Missing XeSS DLL exports $missing")
    }

    fun summary(): String = "${native.size} records, ${native.values.sumOf { it.fields.size }} fields, " +
        "${constants.size} enumerators, ${symbols.size} symbols, 1 callback, both accessor directions"

    private fun accessors(model: NStruct.Impl<*>) = Class.forName(model.javaClass.name + "Kt").declaredMethods

    private fun NativeField.value(bytes: ByteArray): Any {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        return when (type) {
            "uint16_t" -> buffer.short
            "uint32_t", "VkFormat", "D3D12_RESOURCE_STATES" -> buffer.int
            "float" -> buffer.float
            "xess_quality_settings_t" -> XessQuality.fromNativeData(buffer.int)
            "xefg_swapchain_result_t" -> XefgResult.fromNativeData(buffer.int)
            "xefg_swapchain_resource_type_t" -> XefgResourceType.fromNativeData(buffer.int)
            "xefg_swapchain_resource_validity_t" -> XefgResourceValidity.fromNativeData(buffer.int)
            "xefg_swapchain_ui_mode_t" -> XefgUiMode.fromNativeData(buffer.int)
            else -> buffer.long
        }
    }
}
