package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.d3d12.DirectRenderer
import net.echonolix.caelum.upscaling.d3d12.Windows
import net.echonolix.caelum.upscaling.vulkan.VulkanRenderer
import net.echonolix.caelum.upscaling.scene.Backend
import net.echonolix.caelum.upscaling.scene.Mode
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

fun main(args: Array<String>) {
    val backend = args.single()
    val run = System.getProperty("demoRun") ?: Instant.now().toString().replace(':', '-') + "-" + UUID.randomUUID().toString().take(8)
    require(run.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,100}")))
    val base = Path.of(System.getProperty("demoEvidence"), run)
    if (backend == "matrix") {
        smoke(base, run)
        return
    }
    val options = Options.read(backend)
    repeat(options.repeat) { iteration ->
        if (iteration > 0 && options.backend == Backend.D3D12) Windows.consumePreviousQuit()
        val root = if (iteration == 0) base else base.resolve("repeat-${iteration + 1}")
        Evidence(options, root.resolve(backend).resolve(options.mode.name.lowercase())).use { evidence ->
            try {
                Lifetime().use { resources ->
                    val renderer: Renderer = when (options.backend) {
                        Backend.D3D12 -> DirectRenderer(resources, options, evidence)
                        Backend.VULKAN -> VulkanRenderer(resources, options, evidence)
                    }
                    drive(renderer, options, evidence)
                }
                evidence.finish()
            } catch (e: Throwable) {
                evidence.failed(e)
                throw e
            }
        }
    }
}

private fun smoke(base: Path, run: String) {
    check(!base.exists()) { "Run already exists at $base" }
    base.createDirectories()
    val results = linkedMapOf<String, Int>()
    for (backend in Backend.entries) {
        val name = backend.name.lowercase()
        for (mode in Mode.entries.filter { it.accelerated }) {
            val vendor = mode.name.lowercase()
            val cmd = mutableListOf(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED", "-Xmx2g", "-DdemoRun=$run", "-Dupscaler=$vendor",
            )
            val props = System.getProperties()
            for (key in props.stringPropertyNames().filter { it.startsWith("demo") && it != "demoRun" }) {
                cmd += "-D$key=${props.getProperty(key)}"
            }
            if (!props.containsKey("demoHidden")) cmd += "-DdemoHidden=true"
            if (!props.containsKey("demoFrames")) cmd += "-DdemoFrames=120"
            cmd += listOf("-cp", System.getProperty("java.class.path"), "net.echonolix.caelum.upscaling.MainKt", name)
            val child = ProcessBuilder(cmd).inheritIO().start()
            val status = if (child.waitFor(10, TimeUnit.MINUTES)) child.exitValue() else {
                child.destroyForcibly().waitFor()
                -1
            }
            results["$name/$vendor"] = status
            base.resolve("matrix.json").writeText(json(results))
        }
    }
    check(results.all { it.value == 0 }) { "Incomplete runs $results at $base" }
}
