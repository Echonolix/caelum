package net.echonolix.caelum.xess

import org.junit.jupiter.api.Tag
import java.io.OutputStream
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlin.io.path.*
import kotlin.test.*

class XessUpstreamTest {
    private lateinit var output: Path

    private fun directory(variable: String): Path {
        val value = System.getenv(variable) ?: error("Set $variable for the requested native ABI check")
        val path = Path.of(value)
        check(path.isAbsolute && path.isDirectory()) { "$variable must name an existing absolute directory, got $path" }
        return path.normalize()
    }

    private fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
        return HexFormat.of().withUpperCase().formatHex(digest.digest())
    }

    private fun run(logName: String, vararg command: String): String {
        val log = output.resolve(logName)
        val process = ProcessBuilder(*command).directory(output.toFile()).redirectErrorStream(true)
            .redirectOutput(log.toFile()).start()
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Timed out running ${command.first()}, see $log")
        }
        val text = log.readText()
        assertEquals(0, process.exitValue(), "${command.first()} failed, see $log\n${text.takeLast(2400)}")
        return text
    }

    @Test @Tag("native")
    fun verifyOriginalDeclarationsAndRuntime() = verify(IntelApi.SR)

    @Test @Tag("xell")
    fun verifyXellDeclarationsAndRuntime() = verify(IntelApi.XELL)

    @Test @Tag("xefg")
    fun verifyXefgDeclarationsAndRuntime() = verify(IntelApi.XEFG)

    private fun verify(api: IntelApi) {
        check(System.getProperty("os.name").startsWith("Windows") && System.getProperty("os.arch") == "amd64") {
            "The $api upstream probe requires Windows x64"
        }
        output = Path.of(if (api == IntelApi.SR) "build/upstream" else "build/upstream-${api.probe}")
            .toAbsolutePath().createDirectories()
        val sdk = directory("CAELUM_XESS_SDK")
        val vulkan = if (api == IntelApi.SR) directory("CAELUM_VULKAN_HEADERS") else null
        val pinned = if (vulkan != null) {
            val roots = mapOf("xess" to sdk, "vulkan" to vulkan)
            Path.of("upstream.sha256").readLines().associate { line ->
                val (hash, path) = line.split("  ")
                roots.getValue(path.substringBefore('/')).resolve(path.substringAfter('/')) to hash
            }
        } else {
            val folder = if (api == IntelApi.XELL) "xell" else "xess_fg"
            Path.of("optional.sha256").readLines().mapNotNull { line ->
                val (hash, path) = line.split("  ")
                if (path.startsWith("inc/$folder/") || path == "bin/${api.dll}") sdk.resolve(path) to hash else null
            }.toMap().also { assertEquals(3, it.size, "Two vendor headers and one DLL for $api") }
        }
        for ((file, expected) in pinned) {
            assertTrue(file.isRegularFile(), "Missing pinned XeSS test input $file")
            assertEquals(expected, sha256(file), "Unpinned SDK input or Git LFS placeholder in $file")
        }
        val source = Path.of("src/test/cpp/${api.probe}_probe.cpp").toAbsolutePath()
        val flags = listOfNotNull(
            "clang++.exe", "--target=x86_64-pc-windows-msvc", "-std=c++17", "-I${sdk.resolve("inc")}",
            vulkan?.let { "-I$it" }, source.toString(),
        ).toTypedArray()
        val compiler = run("compiler.txt", "clang++.exe", "--version")
        val includes = run("includes.txt", *flags, "-H", "-o", "abi_probe.exe")
        val headers = includes.lineSequence().filter { it.startsWith('.') }
            .map { Path.of(it.substringAfter(' ')).normalize() }.filterNot { it.startsWith(source.parent) }.toSet()
        assertTrue(headers.containsAll(pinned.keys.filter { it.extension == "h" }), "Compiler used unexpected SDK headers")
        output.resolve("headers.sha256").writeLines(headers.sorted().map { "${sha256(it)}  $it" })
        fun ast(name: String): String = run(
            "ast-$name.txt", *flags, "-DCAELUM_XESS_AST", "-fsyntax-only",
            "-Xclang", "-ast-dump", "-Xclang", "-ast-dump-filter=$name",
        )

        val exe = output.resolve("abi_probe.exe").toString()
        val report = run("oracle.txt", exe, "emit", "from-c.bin")
        val abi = XessAbi(report, api)
        val declarations = ast(api.astFilter)
        abi.checkDeclarations(if (api == IntelApi.SR) declarations + "\n" + ast("VkImageSubresourceRange") else declarations)
        abi.checkBinding()
        val kotlinBytes = abi.roundTrip(output.resolve("from-c.bin").readBytes())
        output.resolve("from-kotlin.bin").writeBytes(kotlinBytes)
        run("checked.txt", exe, "verify", "from-kotlin.bin")

        val library = sdk.resolve("bin/${api.dll}")
        val dll = run("exports.txt", "llvm-readobj.exe", "--file-headers", "--coff-exports", library.toString())
        assertContains(dll, "IMAGE_FILE_MACHINE_AMD64")
        val exports = dll.lineSequence().map(String::trim).filter { it.startsWith("Name: ${api.astFilter}") }
            .map { it.removePrefix("Name: ") }.toSet()
        abi.checkExports(exports)
        rejectCorruptedEvidence(report, exports, api)

        val nativeVersion = run("version.txt", exe, "version", library.toString()).trim()
        var extra: String? = null
        val version = when (api) {
            IntelApi.SR -> XessRuntime.load(library).use { runtime ->
                for (function in XessFunction.entries) runtime.raw.resolve(function)
                val requirements = runtime.vulkanInstanceRequirements()
                assertTrue(requirements.minApiVersion > 0)
                assertTrue(requirements.extensions.all { it.startsWith("VK_") })
                extra = "Vulkan instance requirements $requirements"
                runtime.version()
            }
            IntelApi.XELL -> XellRuntime.load(library).use { it.version() }
            IntelApi.XEFG -> XefgRuntime.load(library).use { it.version() }
        }
        assertEquals(nativeVersion, "$version.${version.reserved}")
        val summary = listOfNotNull(
            compiler.lineSequence().first(),
            "Windows x64 ${api.dll} $nativeVersion, ${headers.size} direct and transitive headers",
            abi.summary(),
            "Rejected missing field, changed offset, changed signedness and missing symbol",
            if (api == IntelApi.XEFG) "Rejected bool for uint8_t and a truncated matrix" else null,
            extra,
        )
        output.resolve("summary.txt").writeLines(summary)
        summary.forEach(::println)
    }

    private fun rejectCorruptedEvidence(report: String, exports: Set<String>, api: IntelApi) {
        val field = if (api == IntelApi.XELL) "modeBits" else "resetHistory"
        val reset = report.lineSequence().first { it.startsWith("F $field ") }
        val offset = reset.split(' ')[2].toInt()
        val mutations = listOf(
            report.replaceFirst(reset, ""),
            report.replaceFirst(reset, reset.replaceFirst(" $offset ", " ${offset + 4} ")),
            report.replaceFirst(reset, reset.replace("uint32_t", "int32_t")),
        )
        for (mutated in mutations) assertFailsWith<AssertionError> { XessAbi(mutated, api).checkBinding() }
        assertFailsWith<AssertionError> { XessAbi(report, api).checkExports(exports - api.functions.keys.last()) }
        if (api == IntelApi.XEFG) {
            assertFailsWith<AssertionError> { XessAbi(report.replace("ippcu", "ippbu"), api).checkBinding() }
            assertFailsWith<AssertionError> { XessAbi(report.replace("float[16]", "float[15]"), api).checkBinding() }
        }
    }
}
