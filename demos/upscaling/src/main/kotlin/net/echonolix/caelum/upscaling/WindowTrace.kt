package net.echonolix.caelum.upscaling

import net.echonolix.caelum.upscaling.scene.Size
import java.io.BufferedWriter
import java.lang.foreign.MemorySegment
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.io.path.isRegularFile

internal const val TRACE_START = 104
internal const val TRACE_END = 160
internal const val TRACE_FPS = 24

/** This child only accepts our own HWND. A compositor sample is independent of
 * a render-target readback, but does not measure physical panel scan-out. */
internal class WindowTrace(
    private val evidence: Evidence,
    hwnd: MemorySegment,
    size: Size,
    pump: () -> Boolean,
) : AutoCloseable {
    private val directory = evidence.directory.resolve("presentation")
    private val process: Process
    private val writer: BufferedWriter
    private var next = TRACE_START
    private var deadline = 0L

    init {
        val executable = System.getenv("CAELUM_WINDOW_TRACE")?.let(Path::of)
            ?: Path.of("demos/upscaling/presentation/build/window-trace.exe")
        val tool = evidence.binary("windowTrace", executable)
        require(hwnd.address() != 0L)
        val mode = if (evidence.options.generation == Generation.OFF) "off" else "on"
        val multiplier = if (mode == "on" && evidence.options.dynamicTarget == 0) evidence.options.interpolated + 1 else 0
        evidence.meta("expectedTraceMultiplier", multiplier)
        process = ProcessBuilder(tool.toString(), hwnd.address().toString(), directory.toAbsolutePath().toString(),
            TRACE_START.toString(), size.width.toString(), size.height.toString(), mode, multiplier.toString())
            .redirectError(evidence.directory.resolve("trace-stderr.log").toFile()).start()
        try {
            writer = process.outputWriter()
            val ready = CompletableFuture<String>()
            Thread.ofVirtual().start {
                try {
                    process.inputReader().use { reader ->
                        ready.complete(reader.readLine() ?: "EOF")
                        reader.forEachLine { evidence.validation("window-trace $it") }
                    }
                } catch (e: java.io.IOException) {
                    ready.completeExceptionally(e)
                }
            }
            val start = System.nanoTime()
            while (!ready.isDone && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15)) {
                check(!pump()) { "Window closed before trace started" }
                Thread.sleep(5)
            }
            check(ready.get(1, TimeUnit.SECONDS) == "READY") { "Window capture unavailable, see trace-stderr.log" }
        } catch (failure: Throwable) {
            process.destroyForcibly().waitFor()
            throw failure
        }
    }

    fun pace() {
        // Only one pacing owner. XeLL, Reflex and Anti-Lag use their vendor cap.
        if (evidence.options.latency != Latency.OFF) return
        while (deadline > System.nanoTime()) LockSupport.parkNanos(deadline - System.nanoTime())
        deadline = System.nanoTime() + 1_000_000_000L / TRACE_FPS
    }

    fun beforePresent(id: Int) {
        check(id == next && id < TRACE_END)
        writer.appendLine(id.toString())
        writer.flush()
        next++
    }

    fun finish(pump: () -> Boolean) {
        check(next == TRACE_END)
        writer.appendLine("END")
        writer.flush()
        val start = System.nanoTime()
        while (!process.waitFor(10, TimeUnit.MILLISECONDS)) {
            check(!pump()) { "Window closed during presentation verification" }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30)) { "Window trace timeout" }
        }
        evidence.meta("traceExit", process.exitValue())
        check(process.exitValue() == 0 && directory.resolve("result.json").isRegularFile()) {
            "Independent presentation verification failed (${process.exitValue()}), see $directory and trace-stderr.log" +
                evidence.generation?.focusDiagnostic().orEmpty()
        }
        evidence.meta("traceResult", 0)
    }

    override fun close() {
        if (process.isAlive) process.destroyForcibly().waitFor()
        writer.close()
    }
}
