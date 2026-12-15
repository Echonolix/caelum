package net.echonolix.caelum.fsr

import net.echonolix.caelum.CTypeName
import net.echonolix.caelum.NStruct
import net.echonolix.caelum.fsr.enums.FFX_DENOISER_DISPATCH_NON_GAMMA_ALBEDO
import net.echonolix.caelum.fsr.enums.FfxApiDispatchDenoiserFlags
import net.echonolix.caelum.fsr.structs.FfxApiConstantBufferAllocation
import org.junit.jupiter.api.Tag
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.PaddingLayout
import java.lang.foreign.ValueLayout.*
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

internal object Upstream {
    val output: Path = Path.of("build/abi").toAbsolutePath()
    val kit: Path = Path.of(requireNotNull(System.getenv("CAELUM_FSR_SDK")) {
        "Set CAELUM_FSR_SDK to AMD FSR SDK v2.4.0"
    }).resolve("Kits/FidelityFX")

    init {
        check(!System.getenv("CAELUM_VULKAN_HEADERS").isNullOrEmpty()) {
            "Set CAELUM_VULKAN_HEADERS to the Vulkan-Headers include directory"
        }
        val process = ProcessBuilder("py", "-3", "src/test/cpp/probe.py").redirectErrorStream(true).start()
        val report = process.inputStream.bufferedReader().readText()
        println(report)
        check(process.waitFor() == 0) { report }
    }

    val oracle = output.resolve("oracle.txt").readLines().map { it.split(' ') }
}

internal class LayoutVerifier(private val extraHeader: String? = null) {
    private val aliases = mapOf("size" to "width", "stride" to "height", "alignment" to "depth")
    private val packageName = "net.echonolix.caelum.fsr"

    private fun generatedNames(folder: String): Set<String> {
        val keyword = if (folder == "structs") "struct" else "enum"
        val extra = Path.of("include").listDirectoryEntries("*.h")
            .filter { it.name != "caelum_fsr.h" && (extraHeader == null || extraHeader == it.name) }
            .flatMap { file -> Regex("(?m)^$keyword (\\w+) \\{").findAll(file.readText())
                .map { it.groupValues[1].replaceFirstChar(Char::uppercaseChar) } }.toSet()
        val all = Path.of("build/generated/ktgen/net/echonolix/caelum/fsr", folder).listDirectoryEntries("*.kt")
            .map { it.nameWithoutExtension }.filterNot { it == "TypeAliases" }.toSet()
        return if (extraHeader != null) all.intersect(extra) else all - extra
    }

    fun checkLayout(data: List<List<String>>) {
        val records = data.filter { it[0] == "record" }
        assertEquals(generatedNames("structs"), records.map { it[1].replaceFirstChar(Char::uppercaseChar) }.toSet())
        for (record in records) {
            val name = record[1]
            val kotlinName = name.replaceFirstChar(Char::uppercaseChar)
            val type = Class.forName("$packageName.structs.$kotlinName")
            val layout = (type.getField("INSTANCE").get(null) as NStruct.Impl<*>).layout
            assertEquals(record[2].toLong(), layout.byteSize(), "sizeof $name")
            assertEquals(record[3].toLong(), layout.byteAlignment(), "alignof $name")
            val fields = data.filter { it[0] == "field" && it[1] == name }
            val actual = layout.memberLayouts().filterNot { it is PaddingLayout }.flatMap { member ->
                val key = member.name().orElseThrow()
                val alias = if (name == "FfxApiResourceDescription") aliases.entries.singleOrNull { it.value == key } else null
                if (alias == null) listOf(key) else listOf(key, alias.key)
            }
            assertEquals(fields.map { it[2] }, actual, "Field names and order of $name")
            val getters = Class.forName("$packageName.structs.${kotlinName}Kt").declaredMethods
            for (field in fields) {
                val key = field[2]
                val storage = if (name == "FfxApiResourceDescription") aliases[key] ?: key else key
                val member = groupElement(storage)
                assertEquals(field[3].toLong(), layout.byteOffset(member), "offsetof $name.$key")
                assertEquals(field[4].toLong(), layout.select(member).byteSize(), "sizeof $name.$key")
                val getter = if (storage.startsWith("is") && storage.getOrNull(2)?.isUpperCase() == true) storage
                    else "get" + storage.replaceFirstChar(Char::uppercaseChar)
                val annotations = getters.filter { it.name.startsWith("$getter-") && it.name.endsWith("\$annotations") }
                assertEquals(2, annotations.size, "NPointer and NValue getters for $name.$key")
                for (method in annotations) {
                    val cType = method.getAnnotation(CTypeName::class.java).name
                    val kind = when {
                        cType.endsWith("*") -> "ptr"
                        cType.startsWith("struct ") || cType in setOf("FfxApiResource[4]", "FfxApiFloat4[4]") -> "group"
                        cType == "float" || cType.startsWith("float[") -> "float"
                        cType == "uint8_t" && (extraHeader == "framegeneration.h" ||
                            name == "ffxDispatchDescUpscale" && key in setOf("reset", "enableSharpening")) -> "bool"
                        cType.startsWith("uint") -> "uint"
                        cType.startsWith("int") -> "int"
                        else -> error("Unknown generated CTypeName $cType")
                    }
                    assertEquals(field[5], kind, "Signedness and carrier of $name.$key")
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun checkEnumsAndConstants(rows: List<List<String>>) {
        val groups = rows.filter { it[0] == "enum" }.groupBy { it[1] }
        assertEquals(generatedNames("enums"), groups.keys)
        for ((name, values) in groups) {
            val type = Class.forName("$packageName.enums.$name")
            val entries = type.enumConstants.associate { (it as Enum<*>).name to (type.getMethod("getValue").invoke(it) as Int) }.toMutableMap()
            if (name == "FfxApiDispatchDenoiserFlags") {
                entries["FFX_DENOISER_DISPATCH_NON_GAMMA_ALBEDO"] =
                    FfxApiDispatchDenoiserFlags.FFX_DENOISER_DISPATCH_NON_GAMMA_ALBEDO.value
            }
            assertTrue(values.all { it[3] == "4" })
            assertEquals(values.associate { it[2] to it[4].toInt() }, entries)
        }
        val holder = when (extraHeader) {
            "framegeneration.h" -> "FfxFrameGenerationConstantsKt"
            "denoiser.h" -> "FfxDenoiserConstantsKt"
            else -> "FfxConstantsKt"
        }
        val constants = Class.forName("$packageName.$holder").fields.associate {
            val raw = it.get(null)
            it.name to if (raw is Int) raw.toUInt().toULong() else (raw as Long).toULong()
        }
        assertEquals(rows.filter { it[0] == "constant" }.associate { it[1] to it[2].toULong() }, constants)
    }
}

@Tag("upstream")
internal class UpstreamAbiTest {
    private val rows = Upstream.oracle
    private val verifier = LayoutVerifier()

    @Test
    fun originalLayoutsAndDamagedCopies() = with(verifier) {
        checkLayout(rows)
        val usage = rows.single { it.take(3) == listOf("field", "FfxApiResourceDescription", "usage") }
        assertFailsWith<AssertionError> { checkLayout(rows.filterNot { it === usage }) }
        for ((index, replacement) in listOf(3 to "27", 5 to "int")) {
            val bad = rows.map { if (it !== usage) it else it.toMutableList().apply { this[index] = replacement } }
            assertFailsWith<AssertionError> { checkLayout(bad) }
        }
        val expanded = rows.map {
            if (it.take(2) == listOf("record", "FfxApiResourceDescription")) listOf(it[0], it[1], "44", "4") else it
        }
        assertFailsWith<AssertionError> { checkLayout(expanded) }
        Unit
    }

    @Test
    fun completeEnumsAndCompilerEvaluatedMacros() = verifier.checkEnumsAndConstants(rows)

    @Test
    fun resourceConversionsMatchOriginalInlineHelpers() {
        for (row in rows.filter { it[0] == "format" }) {
            val i = row[1].toInt()
            assertEquals(row[2].toUInt(), FsrResources.surfaceFormatDX12(i), "DXGI format $i")
            assertEquals(row[3].toUInt(), FsrResources.surfaceFormatVK(i), "VkFormat $i")
            assertEquals(row[4].toUInt(), FsrResources.gammaFormat(i.toUInt()), "gamma $i")
            assertEquals(row[5] == "1", FsrResources.isDepthFormat(i))
            assertEquals(row[6] == "1", FsrResources.isStencilFormat(i))
        }
        for (row in rows.filter { it[0] in setOf("dx", "vk", "buffer") }) {
            val actual = when (row[0]) {
                "dx" -> FsrResources.describeDX12(row[1].toInt(), row[2].toInt(), 0x100004321uL, 73u, row[3].toUInt(), 5u, 4u, 16u)
                "vk" -> FsrResources.describeImageVK(row[1].toInt(), row[2].toInt(), 135u, 77u, 3u, 4u, 6u, 24u, 8u, row[3].toUInt())
                else -> FsrResources.describeBufferVK(0x10000ab12uL, 0x120u, 16u)
            }
            val fields = row.takeLast(9).map { it.toUInt() }
            val expected = FsrResourceDescription(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6], fields[7])
            assertEquals(expected, actual, row.toString())
        }
    }

    private fun checkExports(entries: List<String>) {
        assertEquals(setOf("ffxCreateContext", "ffxDestroyContext", "ffxConfigure", "ffxQuery", "ffxDispatch"), entries.toSet())
    }

    @Test
    fun signedLibrariesDescriptorsAndMissingSymbol() {
        val exported = rows.filter { it[0] == "exports" }
        assertEquals(4, exported.size)
        for (row in exported) {
            checkExports(row.drop(2))
            assertFailsWith<AssertionError> { checkExports(row.drop(3)) }
        }
        assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), FsrFunctions.CREATE_CONTEXT)
        for (descriptor in listOf(FsrFunctions.DESTROY_CONTEXT, FsrFunctions.CONFIGURE, FsrFunctions.QUERY, FsrFunctions.DISPATCH)) {
            assertEquals(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), descriptor)
        }
        with(FsrCallbackDescriptors) {
            assertEquals(FunctionDescriptor.ofVoid(JAVA_INT, ADDRESS), MESSAGE)
            assertEquals(FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG), ALLOC)
            assertEquals(FunctionDescriptor.ofVoid(ADDRESS, ADDRESS), DEALLOC)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS), DX12_RESOURCE_ALLOCATOR)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), DX12_RESOURCE_DEALLOCATOR)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_BOOLEAN, ADDRESS, ADDRESS), DX12_HEAP_ALLOCATOR)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG), DX12_HEAP_DEALLOCATOR)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT), VK_RESOURCE_ALLOCATOR)
            assertEquals(FunctionDescriptor.of(JAVA_INT, JAVA_INT), VK_RESOURCE_DEALLOCATOR)
            assertEquals(FunctionDescriptor.of(FfxApiConstantBufferAllocation.layout, ADDRESS, JAVA_LONG), CONSTANT_BUFFER_ALLOCATOR)
        }
        for (api in FsrApi.entries) {
            val path = Upstream.kit.resolve("signedbin/amd_fidelityfx_loader_${api.suffix}.dll")
            FsrRuntime.load(path).use { runtime ->
                assertEquals(api, runtime.api)
                assertEquals(path.toRealPath(), runtime.loaderPath)
                println("Resolved 5 ${runtime.api} exports and pinned ${runtime.upscalerPath.fileName}")
            }
        }
    }
}
