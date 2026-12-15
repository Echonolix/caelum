package net.echonolix.caelum.xess

import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.VkDevice
import net.echonolix.caelum.vulkan.handles.VkPhysicalDevice
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.file.Files
import java.nio.file.Path

/** Owns one scoped XeSS dispatcher lookup. Create, use and close it on the same thread. */
public class XessRuntime private constructor(
    public val path: Path, private val arena: Arena, lookup: SymbolLookup,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var liveContexts = 0
    public val raw: XessRaw = XessRaw(this, lookup)

    internal fun requireOwner() {
        check(Thread.currentThread() === owner) { "XeSS runtime and contexts belong to thread ${owner.name}" }
    }

    internal fun requireOpen() {
        requireOwner()
        check(arena.scope().isAlive) { "XeSS runtime is closed" }
    }

    /** Version advertised by the dispatcher. For the selected implementation see XessContext.intelXeFXVersion. */
    public fun version(): XessVersion = readVersion { raw.xessGetVersion(it).checkXess(XessFunction.xessGetVersion) }

    public fun vulkanInstanceRequirements(): XessInstanceRequirements = Arena.ofConfined().use { scope ->
        val count = scope.allocate(JAVA_INT)
        val names = scope.allocate(ADDRESS)
        val version = scope.allocate(JAVA_INT)
        raw.xessVKGetRequiredInstanceExtensions(count, names, version)
            .checkXess(XessFunction.xessVKGetRequiredInstanceExtensions)
        XessInstanceRequirements(version.get(JAVA_INT, 0), copyExtensions(count, names))
    }

    public fun vulkanDeviceExtensions(physicalDevice: VkPhysicalDevice): List<String> = Arena.ofConfined().use { scope ->
        val count = scope.allocate(JAVA_INT)
        val names = scope.allocate(ADDRESS)
        raw.xessVKGetRequiredDeviceExtensions(physicalDevice.instance.pointer(), physicalDevice.pointer(), count, names)
            .checkXess(XessFunction.xessVKGetRequiredDeviceExtensions)
        copyExtensions(count, names)
    }

    /**
     * Patches a caller-owned writable VkPhysicalDeviceFeatures2 chain, or requests a new chain with NULL.
     * Use the returned head in VkDeviceCreateInfo.pNext with pEnabledFeatures null. Keep this runtime
     * and the original chain alive through vkCreateDevice. Never free nodes allocated by XeSS.
     */
    public fun vulkanDeviceFeatures(
        physicalDevice: VkPhysicalDevice, head: MemorySegment = MemorySegment.NULL,
    ): MemorySegment = Arena.ofConfined().use { scope ->
        require(head.isNative && !head.isReadOnly) { "Feature chain must be writable native memory" }
        val chain = scope.allocate(ADDRESS)
        chain.set(ADDRESS, 0, head)
        raw.xessVKGetRequiredDeviceFeatures(physicalDevice.instance.pointer(), physicalDevice.pointer(), chain)
            .checkXess(XessFunction.xessVKGetRequiredDeviceFeatures)
        chain.get(ADDRESS, 0)
    }

    /** Borrows the device through context destruction. */
    public fun createD3D12Context(device: ComRef<*>): XessD3D12Context {
        requireOpen()
        return device.withComAddress("ID3D12Device") { address ->
            create(
                XessFunction.xessD3D12CreateContext,
                { out -> raw.xessD3D12CreateContext(address, out) },
                { context, scope -> XessD3D12Context(this, context, scope, device) },
            )
        }
    }

    /** Borrows the device and its physical device and instance through context destruction. */
    public fun createVulkanContext(device: VkDevice): XessVulkanContext = create(
        XessFunction.xessVKCreateContext,
        { out -> raw.xessVKCreateContext(device.instance.pointer(), device.physicalDevice.pointer(), device.pointer(), out) },
        { context, scope -> XessVulkanContext(this, context, scope, device) },
    )

    private inline fun <T : XessContext> create(
        function: XessFunction, acquire: (MemorySegment) -> Int, wrap: (MemorySegment, Arena) -> T,
    ): T {
        // Fail a partial installation before acquiring any native ownership. Only the
        // chosen backend is required. Pipeline precompilation and tuning stay optional.
        raw.resolve(XessFunction.xessDestroyContext)
        raw.resolve(XessFunction.xessIsOptimalDriver)
        raw.resolve(XessFunction.xessGetProperties)
        raw.resolve(XessFunction.xessGetOptimalInputResolution)
        if (function == XessFunction.xessD3D12CreateContext) {
            raw.resolve(XessFunction.xessD3D12Init)
            raw.resolve(XessFunction.xessD3D12GetInitParams)
            raw.resolve(XessFunction.xessD3D12Execute)
        } else {
            raw.resolve(XessFunction.xessVKInit)
            raw.resolve(XessFunction.xessVKGetInitParams)
            raw.resolve(XessFunction.xessVKExecute)
        }
        val scope = Arena.ofConfined()
        var handle = MemorySegment.NULL
        try {
            val out = scope.allocate(ADDRESS)
            acquire(out).checkXess(function)
            handle = out.get(ADDRESS, 0)
            check(handle.address() != 0L) { "${function.name} returned success with a null context" }
            val context = wrap(handle, scope)
            liveContexts++
            return context
        } catch (failure: Throwable) {
            if (handle.address() != 0L) {
                try {
                    raw.xessDestroyContext(handle).checkXess(XessFunction.xessDestroyContext)
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
            }
            scope.close()
            throw failure
        }
    }

    internal fun released() {
        liveContexts--
    }

    override fun close() {
        requireOwner()
        if (!arena.scope().isAlive) return
        check(liveContexts == 0) { "Close all $liveContexts live XeSS contexts before unloading the runtime" }
        arena.close()
    }

    public companion object {
        /** Load a trusted, explicitly selected libxess.dll. Resolves optional and backend symbols on first use. */
        public fun load(path: Path): XessRuntime {
            val file = path.toAbsolutePath().normalize()
            if (!Files.isRegularFile(file)) throw XessLoadException("Missing XeSS DLL at $file")
            return open(file) { scope ->
                try {
                    SymbolLookup.libraryLookup(file, scope)
                } catch (cause: IllegalArgumentException) {
                    throw XessLoadException("Could not load XeSS DLL at $file", cause)
                } catch (cause: UnsatisfiedLinkError) {
                    throw XessLoadException("Could not load XeSS DLL at $file", cause)
                }
            }
        }

        internal fun open(path: Path, lookup: (Arena) -> SymbolLookup): XessRuntime {
            val arena = Arena.ofConfined()
            try {
                val runtime = XessRuntime(path, arena, lookup(arena))
                runtime.raw.resolve(XessFunction.xessGetVersion)
                return runtime
            } catch (failure: Throwable) {
                arena.close()
                throw failure
            }
        }

        private fun copyExtensions(count: MemorySegment, names: MemorySegment): List<String> {
            val size = count.get(JAVA_INT, 0)
            if (size == 0) return emptyList()
            val pointer = names.get(ADDRESS, 0)
            check(size > 0 && pointer.address() != 0L) { "XeSS returned an invalid extension array" }
            val entries = pointer.reinterpret(size * ADDRESS.byteSize())
            return List(size) { index ->
                val name = entries.getAtIndex(ADDRESS, index.toLong())
                check(name.address() != 0L) { "XeSS returned null for extension $index" }
                // VK_MAX_EXTENSION_NAME_SIZE includes the terminating NUL.
                name.reinterpret(256).getString(0)
            }
        }
    }
}
