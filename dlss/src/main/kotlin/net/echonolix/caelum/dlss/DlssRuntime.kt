package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NType
import net.echonolix.caelum.dlss.consts.CDL_EXTENSION_NAME_SIZE
import net.echonolix.caelum.dlss.handles.DlssParametersHandle
import net.echonolix.caelum.dlss.handles.DlssSessionHandle
import net.echonolix.caelum.dlss.structs.*
import net.echonolix.caelum.dxgi.com.ComPtr
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.vulkan.handles.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.nio.charset.StandardCharsets.UTF_16LE
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** A bridge loaded from a single absolute DLL path, confined to the loading thread. */
public class DlssRuntime internal constructor(
    public val bridgePath: Path,
    private val arena: Arena,
    public val raw: DlssRaw,
) : AutoCloseable {
    private val thread = Thread.currentThread()
    private var sessions = 0
    private var closed = false

    public companion object {
        private val devices = ConcurrentHashMap.newKeySet<DeviceKey>()

        public fun load(path: Path): DlssRuntime {
            require(path.isAbsolute && Files.isRegularFile(path)) { "Missing absolute DLSS bridge file $path" }
            val canonical = path.toRealPath()
            val arena = Arena.ofConfined()
            try {
                val symbols = SymbolLookup.libraryLookup(canonical, arena)
                return DlssRuntime(canonical, arena, DlssRaw(symbols))
            } catch (failure: Throwable) {
                try {
                    arena.close()
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
    }

    private data class DeviceKey(val backend: String, val handle: Long)

    internal fun checkOpen() {
        check(Thread.currentThread() === thread) { "DLSS runtime belongs to a different thread" }
        check(!closed) { "DLSS runtime is closed" }
    }

    public fun vulkanInstanceExtensions(project: DlssProject): List<String> =
        extensions(project, "VULKAN_GetFeatureInstanceExtensionRequirements", raw::vulkanInstanceExtensions)

    public fun vulkanDeviceExtensions(project: DlssProject, physicalDevice: VkPhysicalDevice): List<String> =
        extensions(project, "VULKAN_GetFeatureDeviceExtensionRequirements") { input, out ->
            raw.vulkanDeviceExtensions(input, physicalDevice.instance.address(), physicalDevice.address(), out)
        }

    private inline fun extensions(
        project: DlssProject,
        operation: String,
        query: (MemorySegment, MemorySegment) -> DlssResult,
    ): List<String> {
        checkOpen()
        return Arena.ofConfined().use { scope ->
            val input = project.marshal(scope)
            val output = scope.allocate(CdlExtensions.layout)
            val info = NPointer<CdlExtensions>(output.address())
            raw.checked(operation, query(input, output))
            val count = info.count.toInt()
            check(count in 0..4096) { "Invalid extension count from $operation" }
            if (count == 0) return emptyList()
            val bytes = CDL_EXTENSION_NAME_SIZE.toLong()
            val names = scope.allocate(bytes * count, 1)
            info.names = NPointer(names.address())
            info.capacity = info.count
            raw.checked(operation, query(input, output))
            check(info.count <= count.toUInt()) { "Extension capacity exceeded in $operation" }
            List(info.count.toInt()) { index ->
                names.asSlice(index * bytes, bytes).getString(0).also { check(it.isNotEmpty()) }
            }
        }
    }

    /** For an existing device, pass the extensions actually enabled during its creation. */
    public fun checkVulkanExtensions(
        project: DlssProject,
        physicalDevice: VkPhysicalDevice,
        enabledInstance: Set<String>,
        enabledDevice: Set<String>,
    ) {
        val missingInstance = vulkanInstanceExtensions(project) - enabledInstance
        val missingDevice = vulkanDeviceExtensions(project, physicalDevice) - enabledDevice
        require(missingInstance.isEmpty() && missingDevice.isEmpty()) {
            "Recreate Vulkan objects with enabled DLSS extensions. Missing instance=$missingInstance device=$missingDevice"
        }
    }

    public fun vulkanRequirements(project: DlssProject, physicalDevice: VkPhysicalDevice): DlssRequirements =
        requirements(project, "VULKAN_GetFeatureRequirements") { input, out ->
            raw.vulkanRequirements(input, physicalDevice.instance.address(), physicalDevice.address(), out)
        }

    public fun d3d12Requirements(project: DlssProject, adapter: ComRef<*>): DlssRequirements =
        requirements(project, "D3D12_GetFeatureRequirements") { input, out ->
            adapter.withCom("IDXGIAdapter") { raw.d3d12Requirements(input, it, out) }
        }

    private inline fun requirements(
        project: DlssProject,
        operation: String,
        query: (MemorySegment, MemorySegment) -> DlssResult,
    ): DlssRequirements {
        checkOpen()
        return Arena.ofConfined().use { scope ->
            val output = scope.allocate(CdlRequirements.layout)
            val result = raw.checked(operation, query(project.marshal(scope), output))
            val req = NPointer<CdlRequirements>(output.address())
            val os = output.asSlice(req.minOSVersion._address - output.address(), 256).getString(0)
            DlssRequirements(req.supportFlags, req.minHardware, os, result)
        }
    }

    /** Retains one COM reference for an owned [ComPtr]. A borrowed [ComRef] must outlive the session. */
    public fun createD3D12Session(project: DlssProject, device: ComRef<*>): DlssD3D12Session {
        checkOpen()
        device.checkType("ID3D12Device")
        return acquire { cleanup ->
            val held = if (device is ComPtr<*>) device.copy().also { cleanup.add(it::close) } else device
            val state = initialize(project, "D3D12", held.address, cleanup) { input, output, _ ->
                raw.initD3D12(input, held.segment, output)
            }
            DlssD3D12Session(state)
        }
    }

    /** Device, loader functions and instance remain borrowed through shutdown. */
    public fun createVulkanSession(
        project: DlssProject,
        device: VkDevice,
        getInstanceProcAddr: MemorySegment,
        getDeviceProcAddr: MemorySegment,
    ): DlssVulkanSession {
        checkOpen()
        require(getInstanceProcAddr.isFunctionAddress() && getDeviceProcAddr.isFunctionAddress()) {
            "Both vkGetInstanceProcAddr and vkGetDeviceProcAddr must be live native function addresses"
        }
        return acquire { cleanup ->
            val state = initialize(project, "VULKAN", device.nativeValue, cleanup) { input, output, scope ->
                val description = scope.allocate(CdlVkDevice.layout)
                val info = NPointer<CdlVkDevice>(description.address())
                info.instance = NPointer<NType>(device.instance.address().address())
                info.physicalDevice = NPointer<NType>(device.physicalDevice.address().address())
                info.device = NPointer<NType>(device.nativeValue)
                info.getInstanceProcAddr = NPointer<NType>(getInstanceProcAddr.address())
                info.getDeviceProcAddr = NPointer<NType>(getDeviceProcAddr.address())
                raw.initVulkan(input, description, output)
            }
            DlssVulkanSession(state, device, getInstanceProcAddr, getDeviceProcAddr)
        }
    }

    private inline fun initialize(
        project: DlssProject,
        backend: String,
        device: Long,
        cleanup: Cleanup,
        init: (MemorySegment, MemorySegment, Arena) -> DlssResult,
    ): SessionState {
        require(device != 0L) { "Null $backend device" }
        NgxOwners.reserve(cleanup, streamline = false)
        val key = DeviceKey(backend, device)
        check(devices.add(key)) { "$backend device already has an NGX session" }
        ++sessions
        cleanup.add {
            devices.remove(key)
            --sessions
        }
        return Arena.ofConfined().use { scope ->
            val cell = scope.allocate(ADDRESS)
            val suffix = if (project.applicationId == null) "_with_ProjectID" else ""
            val operation = "${backend}_Init$suffix"
            val initResult = raw.checked(operation, init(project.marshal(scope), cell, scope))
            val session = DlssSessionHandle(cell.takePointer(operation))
            cleanup.add { raw.checked("${backend}_Shutdown1", raw.shutdown(session)) }
            raw.checked("${backend}_GetCapabilityParameters", raw.getCapabilities(session, cell))
            val table = DlssParametersHandle(cell.takePointer("GetCapabilityParameters"))
            cleanup.add { raw.checked("${backend}_DestroyParameters(capabilities)", raw.destroyParameters(session, table)) }
            val output = scope.allocate(CdlCapabilities.layout)
            raw.checked("$backend ${project.feature}.Available", raw.readCapabilities(session, table, output))
            val c = NPointer<CdlCapabilities>(output.address())
            val capabilities = DlssCapabilities(
                c.available != 0,
                (c.needsDriver != 0).takeIf { DlssResult.ngxSucceeded(c.needsDriverResult) },
                c.minDriverMajor.takeIf { DlssResult.ngxSucceeded(c.minDriverMajorResult) },
                c.minDriverMinor.takeIf { DlssResult.ngxSucceeded(c.minDriverMinorResult) },
                c.featureInitResult.takeIf { DlssResult.ngxSucceeded(c.featureInitQueryResult) },
                c.needsDriverResult, c.minDriverMajorResult, c.minDriverMinorResult, c.featureInitQueryResult,
            )
            SessionState(this, backend, project.feature, session, table, capabilities, initResult, cleanup)
        }
    }

    override fun close() {
        if (closed) return
        checkOpen()
        check(sessions == 0) { "Cannot unload DLSS with $sessions live sessions" }
        arena.close()
        closed = true
    }
}

private fun DlssProject.marshal(scope: Arena): MemorySegment {
    require(featureDll.isAbsolute && featureDll.fileName.toString().equals(feature.dllName, ignoreCase = true) &&
        Files.isRegularFile(featureDll)) { "Expected an absolute ${feature.dllName} path for $feature, got $featureDll" }
    val directory = Files.createDirectories(dataDirectory.toAbsolutePath().normalize())
    require(Files.isWritable(directory)) { "DLSS data directory is not writable $directory" }
    val input = scope.allocate(CdlProject.layout)
    val p = NPointer<CdlProject>(input.address())
    p.projectId = NPointer(scope.allocateFrom(projectId.toString()).address())
    p.engineVersion = NPointer(scope.allocateFrom(engineVersion).address())
    p.dataPath = NPointer(scope.allocateFrom(directory.toString(), UTF_16LE).address())
    p.featurePath = NPointer(scope.allocateFrom(featureDll.toRealPath().parent.toString(), UTF_16LE).address())
    p.applicationId = applicationId ?: 0uL
    p.featureId = feature.value
    return input
}

internal fun VkHandle<*>.address(): MemorySegment {
    val bits = nativeValue
    require(bits != 0L) { "Null Vulkan handle" }
    return MemorySegment.ofAddress(bits)
}

internal fun MemorySegment.isFunctionAddress(): Boolean =
    isNative && scope().isAlive && isAccessibleBy(Thread.currentThread()) && address() != 0L

internal fun MemorySegment.takePointer(operation: String): MemorySegment {
    val pointer = get(ADDRESS, 0)
    check(pointer.address() != 0L) { "$operation returned a null owner" }
    set(ADDRESS, 0, MemorySegment.NULL)
    return pointer
}

internal fun ComRef<*>.checkType(prefix: String) {
    val name = type.name
    require(name.startsWith(prefix) && (prefix.length until name.length).all { name[it] in '0'..'9' }) {
        "Expected $prefix, got $name"
    }
}

internal inline fun <T> ComRef<*>.withCom(prefix: String, crossinline block: (MemorySegment) -> T): T {
    checkType(prefix)
    return if (this is ComPtr<*>) withAddress { block(it) } else block(segment)
}

// Each successful acquisition adds one inverse operation. Run all inverse
// operations even if NGX fails during one, preserving the first failure.
internal class Cleanup {
    private val actions = ArrayDeque<() -> Unit>()

    fun add(action: () -> Unit) { actions.addFirst(action) }

    fun release(cause: Throwable? = null) {
        var failure = cause
        while (actions.isNotEmpty()) {
            try {
                actions.removeFirst().invoke()
            } catch (next: Throwable) {
                if (failure == null) failure = next else failure.addSuppressed(next)
            }
        }
        if (failure != null) throw failure
    }
}

/** Direct NGX may own several devices. Streamline manages NGX process-wide. */
internal object NgxOwners {
    private var direct = 0
    private var interposed = false

    @Synchronized
    fun reserve(cleanup: Cleanup, streamline: Boolean) {
        check(!interposed && (!streamline || direct == 0)) {
            "Cannot mix direct NGX and Streamline ownership or start two Streamline sessions"
        }
        if (streamline) interposed = true else ++direct
        cleanup.add {
            synchronized(this) {
                if (streamline) interposed = false else --direct
            }
        }
    }
}

internal inline fun <T> acquire(block: (Cleanup) -> T): T {
    val cleanup = Cleanup()
    try {
        return block(cleanup)
    } catch (failure: Throwable) {
        cleanup.release(failure)
        throw failure
    }
}
