package net.echonolix.caelum.fsr

import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.VkDevice
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.StandardCharsets.UTF_16LE
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

public enum class FsrApi(internal val suffix: String) {
    D3D12("dx12"),
    VULKAN("vk"),
}

public class FsrException internal constructor(
    public val operation: String,
    public val api: FsrApi,
    public val code: UInt,
    public val provider: FsrVersion?,
) : IllegalStateException("$operation ($api, provider=$provider) returned ffxReturnCode_t $code")

/** One thread-confined loader. Close its contexts after GPU completion before closing this owner. */
public class FsrRuntime internal constructor(
    public val loaderPath: Path,
    internal val effectPath: Path,
    public val api: FsrApi,
    private val arena: Arena,
    lookup: SymbolLookup,
    private val releaseEffects: (() -> Unit)? = null,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var contexts = 0
    private var inCall = false
    public val upscalerPath: Path get() = effectPath
    public val raw: FsrFunctions = FsrFunctions(this, lookup)

    internal fun requireOpen() {
        check(Thread.currentThread() === owner) { "FSR runtime belongs to $owner" }
        check(arena.scope().isAlive) { "FSR runtime is closed" }
        check(!inCall) { "FSR callbacks cannot reenter or unload the active runtime" }
    }

    internal inline fun call(block: () -> Int): UInt {
        requireOpen()
        inCall = true
        try {
            return block().toUInt()
        } finally {
            inCall = false
        }
    }

    internal fun checkResult(operation: String, code: UInt, provider: FsrVersion? = null) {
        if (code != 0u) throw FsrException(operation, api, code, provider)
    }

    internal fun acquired() {
        contexts++
    }

    internal fun released() {
        contexts--
    }

    public fun d3d12(device: ComRef<*>): FsrD3D12Backend {
        requireOpen()
        require(api == FsrApi.D3D12) { "Expected the DX12 loader, got $loaderPath" }
        return FsrD3D12Backend(this, device)
    }

    public fun vulkan(device: VkDevice, getDeviceProcAddr: MemorySegment): FsrVulkanBackend {
        requireOpen()
        require(api == FsrApi.VULKAN) { "Expected the Vulkan loader, got $loaderPath" }
        return FsrVulkanBackend(this, device, getDeviceProcAddr)
    }

    override fun close() {
        if (!arena.scope().isAlive) return
        requireOpen()
        check(contexts == 0) { "Destroy $contexts FSR context(s) before unloading $loaderPath" }
        arena.close()
        releaseEffects?.invoke()
    }

    public companion object {
        // The AMD loader caches call targets in each effect DLL. Releasing an FG
        // context while SR is still loaded must not unload the code behind those
        // targets. Keep only the loaded effects pinned until the last loader closes.
        private class Effects {
            val arena = Arena.ofShared()
            val paths = mutableSetOf<Path>()
            var owners = 0
        }

        private val active = mutableMapOf<Path, Effects>()

        private fun retain(loader: Path, effect: Path) = synchronized(active) {
            val group = active.getOrPut(loader) { Effects() }
            try {
                if (effect !in group.paths) {
                    SymbolLookup.libraryLookup(effect, group.arena)
                    group.paths.add(effect)
                }
                group.owners++
            } catch (failure: Throwable) {
                if (group.owners == 0) {
                    active.remove(loader)
                    failure.closeAfterFailure(group.arena)
                }
                throw failure
            }
        }

        private fun release(loader: Path) = synchronized(active) {
            val group = active.getValue(loader)
            if (--group.owners == 0) {
                active.remove(loader)
                group.arena.close()
            }
        }

        /** Loads the pinned signed AMD 2.4.0 DLL pair. The effect must be next to [loaderDll]. */
        public fun load(loaderDll: Path): FsrRuntime = loadEffect(loaderDll, "upscaler", "upstream.sha256")

        internal fun loadEffect(loaderDll: Path, effectName: String, manifest: String): FsrRuntime {
            require(System.getProperty("os.name").startsWith("Windows") &&
                System.getProperty("os.arch") in setOf("amd64", "x86_64")) { "FSR requires Windows x64" }
            val path = loaderDll.toRealPath()
            val api = FsrApi.entries.firstOrNull {
                path.fileName.toString().equals("amd_fidelityfx_loader_${it.suffix}.dll", ignoreCase = true)
            } ?: throw IllegalArgumentException("Expected an AMD FSR DX12 or Vulkan loader DLL, got $path")
            require(effectName != "denoiser" || api == FsrApi.D3D12) { "FSR Ray Regeneration requires D3D12" }
            val effect = path.resolveSibling("amd_fidelityfx_${effectName}_${api.suffix}.dll").toRealPath()
            verifyDll(path)
            verifyDll(effect, manifest)
            // Frame dispatch can be requested by a replacement swapchain on a native worker.
            // Calls from application code still pass the owner-thread check.
            val arena = if (effectName == "framegeneration") Arena.ofShared() else Arena.ofConfined()
            var retained = false
            try {
                // Check what Windows resolves for each basename, even with an existing loader.
                retain(path, effect)
                retained = true
                verifyLoadedPath(effect, arena)
                val lookup = SymbolLookup.libraryLookup(path, arena)
                verifyLoadedPath(path, arena)
                return FsrRuntime(path, effect, api, arena, lookup) { release(path) }
            } catch (failure: Throwable) {
                failure.closeAfterFailure(arena)
                if (retained) failure.closeAfterFailure(AutoCloseable { release(path) })
                throw failure
            }
        }

        internal fun verifyDll(path: Path, manifest: String = "upstream.sha256") {
            val expected = checkNotNull(FsrRuntime::class.java.getResourceAsStream("/META-INF/caelum-fsr/$manifest"))
                .bufferedReader().useLines { lines ->
                    lines.single { it.substringAfter("  ").equals("signedbin/${path.fileName}", true) }.substringBefore(' ')
                }
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    digest.update(chunk, 0, n)
                }
            }
            require(expected == HexFormat.of().formatHex(digest.digest())) {
                "$path is not the signed FSR SDK 2.4.0 binary (wrong backend, version, architecture or Git LFS pointer)"
            }
        }

        private fun verifyLoadedPath(path: Path, arena: Arena) {
            val kernel = SymbolLookup.libraryLookup("kernel32.dll", arena)
            val linker = Linker.nativeLinker()
            val handle = linker.downcallHandle(
                kernel.find("GetModuleHandleW").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS),
            ).invokeExact(arena.allocateFrom(path.fileName.toString(), UTF_16LE)) as MemorySegment
            check(handle.address() != 0L) { "Windows did not load $path" }
            val buffer = arena.allocate(32768L * 2, 2)
            val count = linker.downcallHandle(
                kernel.find("GetModuleFileNameW").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT),
            ).invokeExact(handle, buffer, 32768) as Int
            check(count in 1 until 32768) { "Unable to identify loaded module $path" }
            val actual = Path.of(buffer.getString(0, UTF_16LE))
            check(Files.isSameFile(path, actual)) { "Already loaded $actual, expected $path" }
        }
    }
}

internal fun Throwable.closeAfterFailure(owner: AutoCloseable) {
    try {
        owner.close()
    } catch (cleanup: Throwable) {
        addSuppressed(cleanup)
    }
}
