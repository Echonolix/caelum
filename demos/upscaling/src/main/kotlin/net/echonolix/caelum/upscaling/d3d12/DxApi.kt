package net.echonolix.caelum.upscaling.d3d12

import net.echonolix.caelum.upscaling.Lifetime
import net.echonolix.caelum.directx.DirectXVersion
import net.echonolix.caelum.directx.api.DirectXApiCatalog
import net.echonolix.caelum.dxgi.api.NativeRecordDeclaration
import net.echonolix.caelum.dxgi.com.*
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandle

internal typealias Com = ComPtr<IUnknown>

/** Only the demo uses late-bound names. Slots, carrier layouts, IIDs and offsets
 * come from the versioned D3D12 profile, including DXGI and D3DCommon. */
internal object Dx {
    private val profile = DirectXApiCatalog.profile(DirectXVersion.DIRECT3D_12)
    private val linker = Linker.nativeLinker()
    private val d3d = SymbolLookup.libraryLookup("d3d12.dll", Arena.global())
    private val dxgi = SymbolLookup.libraryLookup("dxgi.dll", Arena.global())
    private val interfaces = mutableMapOf<String, ComInterface<IUnknown>>()
    private val functions = mutableMapOf<String, MethodHandle>()
    private val methods = mutableMapOf<Pair<String, String>, Pair<Int, MethodHandle>>()

    fun record(name: String): NativeRecordDeclaration =
        profile.catalogs.firstNotNullOf { it.record(name) }

    fun type(name: String): ComInterface<IUnknown> = interfaces.getOrPut(name) {
        val declaration = profile.catalogs.firstNotNullOf { it.interfaceDeclaration(name) }
        ComInterface(declaration.name, Guid.parse(checkNotNull(declaration.iid)), declaration.vtableSize)
    }

    fun call(name: String, vararg args: Any): Int {
        val handle = functions.getOrPut(name) {
            val decl = profile.catalogs.firstNotNullOf { it.function(name) }
            val dll = if (name.startsWith("CreateDXGI")) dxgi else d3d
            linker.downcallHandle(dll.find(name).orElseThrow(), decl.functionDescriptor(profile.types))
        }
        return handle.invokeWithArguments(*args) as Int
    }

    // Interposed addresses only live until the current session unloads.
    fun create(address: MemorySegment?, name: String, vararg args: Any): Int {
        if (address == null) return call(name, *args)
        val decl = profile.catalogs.firstNotNullOf { it.function(name) }
        return linker.downcallHandle(address, decl.functionDescriptor(profile.types)).invokeWithArguments(*args) as Int
    }

    fun method(target: ComRef<*>, name: String, args: Array<out Any>): Any? {
        val type = target.type
        val (slot, call) = methods.getOrPut(type.name to name) {
            val decl = profile.catalogs.firstNotNullOf { it.interfaceDeclaration(type.name) }.requireMethod(name)
            decl.slot to linker.downcallHandle(decl.functionDescriptor(profile.types))
        }
        val address = target.segment
        val function = ComVTable.functionAddress(address, type, slot)
        return call.invokeWithArguments(function, address, *args)
    }
}

internal fun ComRef<*>.call(method: String, vararg args: Any): Any? = Dx.method(this, method, args)

internal fun ComRef<*>.succeed(method: String, vararg args: Any): Int {
    val result = Dx.method(this, method, args) as Int
    HResult(result).check("${type.name}.$method")
    return result
}

internal inline fun Arena.create(type: String, factory: (iid: MemorySegment, out: MemorySegment) -> Int): Com {
    val target = Dx.type(type)
    val result = allocate(ADDRESS)
    HResult(factory(target.iid.allocate(this), result)).check("Create $type")
    return ComPtr.adopt(result.get(ADDRESS, 0L), target)
}

internal class Record(val memory: MemorySegment, private val declaration: NativeRecordDeclaration) {
    val size: Long get() = checkNotNull(declaration.size)

    private fun field(name: String): Long {
        for (member in declaration.fields) {
            val offset = checkNotNull(member.offsetBits) / 8
            if (member.name == name) return offset
            val nested = member.anonymousRecord?.fields?.firstOrNull { it.name == name }
            if (nested != null) return offset + checkNotNull(nested.offsetBits) / 8
        }
        error("Missing ${declaration.name}.$name")
    }

    operator fun get(index: Int): Record = Record(memory.asSlice(index * size, size), declaration)

    fun child(field: String, name: String, index: Int = 0): Record {
        val type = Dx.record(name)
        val bytes = checkNotNull(type.size)
        return Record(memory.asSlice(field(field) + bytes * index, bytes), type)
    }

    fun address(name: String): MemorySegment = memory.asSlice(field(name))
    fun int(name: String, index: Int = 0): Int = memory.get(JAVA_INT, field(name) + 4L * index)
    fun long(name: String): Long = memory.get(JAVA_LONG_UNALIGNED, field(name))
    fun pointer(name: String): MemorySegment = memory.get(ADDRESS, field(name))

    fun i(name: String, value: Int, index: Int = 0) = memory.set(JAVA_INT, field(name) + 4L * index, value)
    fun u16(name: String, value: Int) = memory.set(JAVA_SHORT, field(name), value.toShort())
    fun u8(name: String, value: Int) = memory.set(JAVA_BYTE, field(name), value.toByte())
    fun f(name: String, value: Float) = memory.set(JAVA_FLOAT, field(name), value)
    fun l(name: String, value: Long) = memory.set(JAVA_LONG, field(name), value)
    fun p(name: String, value: MemorySegment) = memory.set(ADDRESS, field(name), value)
}

internal fun Arena.record(name: String, count: Int = 1, init: Record.() -> Unit = {}): Record {
    val type = Dx.record(name)
    return Record(allocate(checkNotNull(type.size) * count, checkNotNull(type.alignment)), type).apply(init)
}

internal object Windows {
    private val kernel = SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
    private val user = SymbolLookup.libraryLookup("user32.dll", Arena.global())

    private fun SymbolLookup.proc(name: String, result: MemoryLayout, vararg params: MemoryLayout): MethodHandle =
        Linker.nativeLinker().downcallHandle(find(name).orElseThrow(), FunctionDescriptor.of(result, *params))

    private val create = kernel.proc("CreateEventW", ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
    private val close = kernel.proc("CloseHandle", JAVA_INT, ADDRESS)
    private val wait = kernel.proc("WaitForSingleObject", JAVA_INT, ADDRESS, JAVA_INT)
    private val title = user.proc("SetWindowTextW", JAVA_INT, ADDRESS, ADDRESS)
    private val foreground = user.proc("GetForegroundWindow", ADDRESS)
    private val activate = user.proc("SetForegroundWindow", JAVA_INT, ADDRESS)
    private val key = user.proc("GetAsyncKeyState", JAVA_SHORT, JAVA_INT)
    private val peek = user.proc("PeekMessageW", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT)
    private val getClient = user.proc("GetClientRect", JAVA_INT, ADDRESS, ADDRESS)
    private val getWindow = user.proc("GetWindowRect", JAVA_INT, ADDRESS, ADDRESS)
    private val setDpi = user.proc("SetThreadDpiAwarenessContext", ADDRESS, ADDRESS)
    private val resize = user.proc("SetWindowPos", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT)

    fun event(): MemorySegment = (create.invokeExact(MemorySegment.NULL, 0, 0, MemorySegment.NULL) as MemorySegment)
        .also { check(it.address() != 0L) { "CreateEventW failed" } }

    fun close(event: MemorySegment) = check((close.invokeExact(event) as Int) != 0)
    fun waitFor(event: MemorySegment) {
        val status = wait.invokeExact(event, 30000) as Int
        check(status == 0) { "D3D12 queue fence wait returned $status" }
    }

    fun focused(hwnd: MemorySegment) = (foreground.invokeExact() as MemorySegment).address() == hwnd.address()

    fun requestForeground(hwnd: MemorySegment) = focused(hwnd) || (activate.invokeExact(hwnd) as Int) != 0

    fun title(hwnd: MemorySegment, text: String) = Arena.ofConfined().use {
        val wide = it.allocateFrom(text, Charsets.UTF_16LE)
        check((title.invokeExact(hwnd, wide) as Int) != 0)
    }

    fun usePhysicalPixels(life: Lifetime) {
        val previous = setDpi.invokeExact(MemorySegment.ofAddress(-4L)) as MemorySegment
        check(previous.address() != 0L)
        life.defer { setDpi.invokeExact(previous) as MemorySegment }
    }

    fun resize(hwnd: MemorySegment, width: Int, height: Int) = Arena.ofConfined().use { arena ->
        val client = arena.allocate(JAVA_INT, 4)
        val bounds = arena.allocate(JAVA_INT, 4)
        check((getClient.invokeExact(hwnd, client) as Int) != 0)
        check((getWindow.invokeExact(hwnd, bounds) as Int) != 0)
        val outerWidth = width + bounds.get(JAVA_INT, 8) - bounds.get(JAVA_INT, 0) - client.get(JAVA_INT, 8)
        val outerHeight = height + bounds.get(JAVA_INT, 12) - bounds.get(JAVA_INT, 4) - client.get(JAVA_INT, 12)
        check((resize.invokeExact(hwnd, MemorySegment.NULL, 0, 0, outerWidth, outerHeight, 0x16) as Int) != 0)
    }

    fun keyDown(code: Int): Boolean = (key.invokeExact(code) as Short) < 0

    // Win32DemoWindow posts WM_QUIT on WM_DESTROY. The queue belongs to this
    // thread and survives a whole-device teardown in --repeat tests.
    fun consumePreviousQuit() = Arena.ofConfined().use {
        val msg = it.allocate(48, 8) // MSG, Windows x64
        peek.invokeExact(msg, MemorySegment.NULL, 0x0012, 0x0012, 1) as Int
    }
}
