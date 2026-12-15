package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.*
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.*

internal fun json(value: Any?): String = when (value) {
    null -> "null"
    is Boolean, is Number, is UInt, is ULong -> value.toString()
    is Map<*, *> -> value.entries.joinToString(",", "{", "}") { json(it.key.toString()) + ":" + json(it.value) }
    is Path -> json(value.toString())
    is Iterable<*> -> value.joinToString(",", "[", "]") { json(it) }
    else -> buildString {
        append('"')
        for (ch in value.toString()) when (ch) {
            '"', '\\' -> append('\\').append(ch)
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            in '\u0000'..'\u001f' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            else -> append(ch)
        }
        append('"')
    }
}

internal fun sha256(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    path.inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}

private fun git(vararg args: String): String = try {
    val process = ProcessBuilder("git", *args).redirectErrorStream(true).start()
    val result = process.inputStream.bufferedReader().readText().trim()
    if (process.waitFor() != 0) "unknown" else result
} catch (_: java.io.IOException) {
    "unknown"
}

private fun sourceHash(): String {
    val paths = git("ls-files", "--cached", "--others", "--exclude-standard", "--",
        "build.gradle.kts", "settings.gradle.kts", "bom/build.gradle.kts",
        "directx/src/test/kotlin/net/echonolix/caelum/directx/demo/d3d11/Win32DemoWindow.kt",
        "demos/upscaling/src", "demos/upscaling/build.gradle.kts", "demos/upscaling/presentation",
        "vulkan/src/objectBase/kotlin/net/echonolix/caelum/vulkan/Vk.kt",
        "vulkan/codegen/src/main/kotlin/net/echonolix/caelum/vulkan/tasks/GenerateHandleTask.kt",
        "dlss", "fsr", "xess")
    if (paths == "unknown") return paths
    val digest = MessageDigest.getInstance("SHA-256")
    for (name in paths.lines().sorted()) {
        val path = Path.of(name)
        if (!path.isRegularFile() || path.extension.equals("md", ignoreCase = true)) continue
        digest.update(name.toByteArray())
        digest.update(sha256(path).toByteArray())
    }
    return digest.digest().toHexString()
}

internal class Evidence(
    val options: Options,
    val directory: Path,
) : AutoCloseable {
    private val metadata = linkedMapOf<String, Any?>()
    private val checks = mutableListOf<Map<String, Any?>>()
    private val frames: BufferedWriter
    private val log: BufferedWriter
    private var lastFence = 0L
    private val resets = mutableListOf<Int>()
    private var validationErrors = 0
    private var validationWarnings = 0
    val generation = if (options.generation != Generation.OFF) GenerationChecks(options) else null
    private val verifier = Verifier(directory, options.mask)
    private val rayVerifier = if (options.ray == RayMode.OFF) null else RayVerifier(options.ray != RayMode.RAW)
    private var count = 0
    private var status = "NOT_RUN"

    init {
        directory.parent.createDirectories()
        Files.createDirectory(directory)
        frames = directory.resolve("frames.jsonl").bufferedWriter()
        log = directory.resolve("validation.log").bufferedWriter()
        val shaders = Path.of(System.getProperty("demoShaders"))
        meta("started", Instant.now())
        meta("requested", options.mode)
        meta("executed", "none")
        meta("backend", options.backend)
        meta("options", options)
        meta("java", System.getProperty("java.runtime.version"))
        meta("os", "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
        meta("git", git("rev-parse", "HEAD"))
        meta("sourceHash", sourceHash())
        val jars = System.getProperty("java.class.path").split(java.io.File.pathSeparatorChar).map { Path.of(it) }
            .filter { it.name.startsWith("caelum-") && it.extension == "jar" }
        meta("caelumJars", jars.associate { it.name to sha256(it) })
        for (vendor in listOf("dlss", "fsr", "xess")) {
            val inputs = Path.of(vendor, "upstream.sha256")
            if (inputs.isRegularFile()) meta("$vendor-inputs", sha256(inputs))
        }
        meta("featureInputs", listOf("xess/optional", "fsr/framegeneration", "fsr/denoiser",
            "fsr/antilag", "fsr/vulkan", "dlss/streamline/upstream").map { Path.of("$it.sha256") }
            .filter { it.isRegularFile() }.associate { it.toString() to sha256(it) })
        meta("workingTree", git("status", "--short", "--untracked-files=all", "--", "xess", "dlss", "fsr", "demos",
            "settings.gradle.kts", "build.gradle.kts", "bom", "vulkan"))
        meta("ktgen", git("-C", "../ktgen", "rev-parse", "HEAD"))
        meta("dxc", shaders.resolve("dxc.txt").readText())
        meta("shaders", shaders.resolve("sha256.txt").readLines())
        meta("scene", mapOf("version" to 1, "near" to Scene.NEAR, "far" to Scene.FAR, "fov" to Scene.FOV, "frameMs" to Scene.FRAME_MS))
        meta("ray", options.ray)
        if (rayVerifier != null) {
            meta("rayScene", mapOf("instances" to RayScene.INSTANCE_COUNT, "samples" to 1,
                "referenceSamples" to options.referenceSamples, "exposure" to 1, "sequenceSeed" to "5bd1e995",
                "referenceSeed" to "98584b97"))
        }
        meta("command", System.getProperty("sun.java.command"))
        meta("properties", System.getProperties().stringPropertyNames().filter {
            it.startsWith("demo") || it == "upscaler"
        }.sorted().associateWith { System.getProperty(it) })
        meta("jvmFlags", java.lang.management.ManagementFactory.getRuntimeMXBean().inputArguments)
        save()
    }

    fun meta(key: String, value: Any?) {
        metadata[key] = value
    }

    fun binary(name: String, path: Path): Path {
        val real = externalFile(path).toRealPath()
        meta(name, mapOf("path" to real, "sha256" to sha256(real), "fileVersion" to fileVersion(real)))
        return real
    }

    @Synchronized
    fun validation(text: String, error: Boolean = false, warning: Boolean = false) {
        log.appendLine(text)
        log.flush()
        if (warning) validationWarnings++
        if (error) {
            validationErrors++
            System.err.println(text)
        }
    }

    fun frame(frame: Frame, tick: Tick, result: Submission) {
        check(frame.id == tick.id)
        check(frame.id == count && result.fence > lastFence) { "Incomplete or out-of-order submission ${frame.id}" }
        if (frame.reset) resets += frame.id
        lastFence = result.fence
        meta("executed", options.mode)
        val image = result.readback
        frames.appendLine(json(mapOf(
            "frame" to count, "input" to frame.input, "output" to frame.output, "quality" to frame.config.quality,
            "jitter" to listOf(frame.jitter.x, frame.jitter.y), "mvScale" to listOf(1, 1), "reset" to frame.reset,
            "view" to frame.view, "paused" to frame.paused, "outputId" to result.outputId.toHexString(), "sampledId" to result.sampledId.toHexString(),
            "status" to result.apiResult, "submit" to true, "fence" to result.fence, "present" to result.present,
            "readback" to (image != null), "slot" to tick.slot, "cpuNs" to tick.measurements(),
            "gpuDurationNs" to result.gpuNs, "reports" to tick.reports,
        )))
        frames.flush()
        generation?.record(tick)
        check(result.outputId != 0L)
        if (frame.view == View.OUTPUT) check(result.outputId == result.sampledId)
        check(frame.capture == (image != null))
        if (image != null) {
            check((image.output ?: image.input).id == result.outputId)
            checks += if (rayVerifier != null) verifier.verifyRays(frame, options, image, rayVerifier)
                else verifier.verify(frame, options.mode, image)
        }
        count++
    }

    fun finish() {
        check(count > 0 && (options.frames == null || count == options.frames)) { "Completed $count frames" }
        verifyResets(count, resets)
        if (options.capture) {
            check(checks.isNotEmpty())
            if (rayVerifier != null) meta("rayChecks", rayVerifier.finish())
        }
        generation?.verify(metadata["traceResult"] == 0)
        meta("frameChecksPassed", true)
        check(validationErrors == 0) { "$validationErrors graphics validation errors, see ${directory.resolve("validation.log")}" }
        status = "PASS"
    }

    fun failed(error: Throwable) {
        status = when (error) {
            is Unsupported -> "UNSUPPORTED"
            is Unavailable, is UnsatisfiedLinkError -> "BLOCKED"
            else -> "FAIL"
        }
        meta("failure", error.message)
        validation(error.stackTraceToString())
    }

    private fun save() {
        meta("status", status)
        if (generation != null) meta("generation", generation.report())
        meta("independentCaptureVerified", metadata["traceResult"] == 0)
        meta("frames", count)
        meta("resets", resets)
        meta("validationErrors", validationErrors)
        meta("validationWarnings", validationWarnings)
        val checked = options.validation && count > 0 && metadata["validation"] != null
        meta("graphicsValidationChecked", checked)
        meta("graphicsValidationPassed", checked && metadata["frameChecksPassed"] == true && validationErrors == 0)
        meta("readbacks", checks.size)
        meta("completeSequence", status == "PASS" && count >= 120 && options.capture && options.view == View.OUTPUT &&
            options.initial == Size(1920, 1080) && options.quality == Quality.QUALITY)
        directory.resolve("run.json").writeText(json(metadata))
        directory.resolve("checks.json").writeText(json(checks))
    }

    override fun close() {
        frames.close()
        log.close()
        meta("finished", Instant.now())
        save()
        println("$status  ${options.backend} / ${options.mode}  $count frames  $directory")
    }
}

internal fun verifyResets(count: Int, actual: List<Int>) {
    check(actual == listOf(0, 64, 80, 96).filter { it < count }) { "Invalid reset sequence $actual" }
}
