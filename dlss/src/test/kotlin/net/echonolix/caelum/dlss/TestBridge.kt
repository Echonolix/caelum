package net.echonolix.caelum.dlss

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dlss.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.charset.StandardCharsets.UTF_16LE
import java.nio.file.Path
import java.util.Optional

/** An in-process FFM test double. Its synthetic handles are only read by upcall stubs. */
internal class TestBridge : AutoCloseable {
    private val arena = Arena.ofConfined()
    private val linker = Linker.nativeLinker()
    private val constants = mutableMapOf("cdl_abi_version" to 2, "cdl_sdk_version" to 0x01360910, "cdl_ngx_version" to 0x15)
    private val functions = mapOf(
        "vk_instance_extensions" to 2, "vk_device_extensions" to 4, "vk_requirements" to 4, "d3d12_requirements" to 3,
        "init_vk" to 3, "init_d3d12" to 3, "get_capabilities" to 2, "read_capabilities" to 3,
        "optimal" to 3, "stats" to 3, "allocate" to 2, "create_vk" to 5, "create_d3d12" to 5,
        "evaluate_vk" to 5, "evaluate_d3d12" to 5, "release" to 2, "destroy" to 2, "shutdown" to 1,
        "evaluate_dlssd_vk" to 5, "evaluate_dlssd_d3d12" to 5,
    )
    private val dispatch = MethodHandles.lookup().findVirtual(
        TestBridge::class.java, "call", MethodType.methodType(
            Long::class.javaPrimitiveType, String::class.java, Array<MemorySegment>::class.java,
        ),
    ).bindTo(this)

    val calls = mutableListOf<String>()
    val failures = mutableMapOf<String, Long>()
    var available = true
    var missingSymbol: String? = null
    var nullOwnerAt: String? = null
    var inspect: (String, Array<MemorySegment>) -> Unit = { _, _ -> }
    private var unexpected: Throwable? = null
    private var nextPointer = 0x710000L
    private val diagnostic = arena.allocateFrom("controlled NGX failure")

    fun wrongVersion(name: String) { constants[name] = 0x777 }
    fun runtime(): DlssRuntime {
        val lookup = SymbolLookup { symbol ->
            val name = symbol.removePrefix("cdl_")
            val constant = constants[symbol]
            val address = when {
                symbol == missingSymbol -> null
                constant != null -> linker.upcallStub(
                    MethodHandles.constant(Int::class.javaPrimitiveType, constant),
                    FunctionDescriptor.of(JAVA_INT), arena,
                )
                symbol == "cdl_last_error" -> linker.upcallStub(
                    MethodHandles.constant(MemorySegment::class.java, diagnostic),
                    FunctionDescriptor.of(ADDRESS), arena,
                )
                else -> {
                    val n = functions.getValue(name)
                    val bound = MethodHandles.insertArguments(dispatch, 0, name).asCollector(Array<MemorySegment>::class.java, n)
                    linker.upcallStub(bound, FunctionDescriptor.of(JAVA_LONG, *Array(n) { ADDRESS }), arena)
                }
            }
            Optional.ofNullable(address)
        }
        return DlssRuntime(Path.of("controlled.dll"), arena, DlssRaw(lookup))
    }

    @Suppress("unused")
    fun call(name: String, args: Array<MemorySegment>): Long {
        // Never allow test assertions to escape across an FFM upcall boundary.
        try {
            calls += name
            inspect(name, args)
            val out = args.last()
            when (name) {
                "init_d3d12", "init_vk", "get_capabilities", "allocate", "create_d3d12", "create_vk" -> {
                    val cell = out.reinterpret(ADDRESS.byteSize())
                    check(cell.get(ADDRESS, 0).address() == 0L) { "$name did not zero its out-cell" }
                    if (name !in failures && name != nullOwnerAt) cell.set(ADDRESS, 0, MemorySegment.ofAddress(++nextPointer))
                }
                "read_capabilities" -> {
                    val p = NPointer<CdlCapabilities>(out.address())
                    p.available = if (available) 1 else 0
                    p.needsDriver = 0
                    p.needsDriverResult = 1u
                    p.minDriverMajor = 589u
                    p.minDriverMajorResult = 1u
                    p.minDriverMinorResult = 0xbad00001u
                    p.featureInitResult = if (available) 1u else 0xbad00001u
                    p.featureInitQueryResult = 1u
                }
                "vk_instance_extensions", "vk_device_extensions" -> {
                    val e = NPointer<CdlExtensions>(out.address())
                    e.count = 2u
                    if (e.names._address != 0L) {
                        check(e.capacity == 2u)
                        val names = MemorySegment.ofAddress(e.names._address).reinterpret(512)
                        names.setString(0, "VK_$name")
                        names.setString(256, "VK_another")
                    }
                }
                "d3d12_requirements", "vk_requirements" -> {
                    val p = NPointer<CdlRequirements>(out.address())
                    p.supportFlags = if (available) 0u else 4u
                    p.minHardware = 0xf0000301u
                    p.minOSVersion("10.0.1")
                }
                "optimal" -> {
                    val q = NPointer<CdlSettings>(out.address())
                    q.renderWidth = 1280u
                    q.renderHeight = 720u
                    q.minWidth = 960u
                    q.minHeight = 540u
                    q.maxWidth = 1440u
                    q.maxHeight = 810u
                }
                "stats" -> {
                    val p = NPointer<CdlStats>(out.address())
                    p.allocatedBytes = 0xf000000011112222uL
                    p.optimizationLevel = 3u
                    p.devBranch = 0u
                }
            }
            return failures[name] ?: 1L
        } catch (t: Throwable) {
            if (unexpected == null) unexpected = t
            return 5L shl 32
        }
    }

    fun assertProject(p: MemorySegment, project: DlssProject) {
        val identity = NPointer<CdlProject>(p.address())
        fun address(ptr: Long) = MemorySegment.ofAddress(ptr).reinterpret(1024)
        check(address(identity.projectId._address).getString(0) == project.projectId.toString())
        check(address(identity.engineVersion._address).getString(0) == project.engineVersion)
        check(address(identity.dataPath._address).getString(0, UTF_16LE) == project.dataDirectory.toAbsolutePath().normalize().toString())
        check(address(identity.featurePath._address).getString(0, UTF_16LE) == project.featureDll.toRealPath().parent.toString())
        check(identity.applicationId == (project.applicationId ?: 0uL))
        check(identity.featureId == project.feature.value)
    }

    override fun close() {
        if (arena.scope().isAlive) arena.close()
        unexpected?.let { throw it }
    }
}
