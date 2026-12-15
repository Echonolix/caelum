package net.echonolix.caelum.xess

import net.echonolix.caelum.dxgi.com.ComRef
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.Path

/** One confined symbol table per separately loaded XeLL or XeSS-FG DLL. */
internal class IntelOptionalLibrary private constructor(
    val path: Path, private val scope: Arena, private val symbols: Array<MethodHandle>,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var live = 0

    fun requireOwner() {
        check(Thread.currentThread() === owner) { "${path.fileName} belongs to thread ${owner.name}" }
    }

    fun requireOpen() {
        requireOwner()
        check(scope.scope().isAlive) { "${path.fileName} has been unloaded" }
    }

    operator fun get(entry: Enum<*>): MethodHandle {
        requireOpen()
        return symbols[entry.ordinal]
    }

    fun <T> create(
        device: ComRef<*>,
        acquire: (MemorySegment, MemorySegment) -> Int,
        destroy: (MemorySegment) -> Unit,
        wrap: (IntelOptionalContext) -> T,
    ): T {
        requireOpen()
        return device.withComAddress("ID3D12Device") { address ->
            val storage = Arena.ofConfined()
            var handle = MemorySegment.NULL
            try {
                val out = storage.allocate(ADDRESS)
                val status = acquire(address, out)
                handle = out.get(ADDRESS, 0)
                check(handle.address() != 0L) { "${path.fileName} succeeded with a null context" }
                val result = wrap(IntelOptionalContext(this, storage, handle, address.address(), status))
                live++
                result
            } catch (failure: Throwable) {
                if (handle.address() != 0L) {
                    try {
                        destroy(handle)
                    } catch (cleanup: Throwable) {
                        failure.addSuppressed(cleanup)
                    }
                }
                storage.close()
                throw failure
            }
        }
    }

    fun released() {
        live--
    }

    override fun close() {
        requireOwner()
        if (!scope.scope().isAlive) return
        check(live == 0) { "Release $live live contexts before unloading ${path.fileName}" }
        scope.close()
    }

    companion object {
        fun <E : Enum<E>> load(
            path: Path, functions: List<E>, descriptor: (E) -> FunctionDescriptor, lookup: SymbolLookup? = null,
        ): IntelOptionalLibrary {
            val absolute = path.toAbsolutePath().normalize()
            if (lookup == null && !Files.isRegularFile(absolute)) throw XessLoadException("Missing DLL at $absolute")
            val scope = Arena.ofConfined()
            try {
                val table = lookup ?: try {
                    SymbolLookup.libraryLookup(absolute, scope)
                } catch (cause: IllegalArgumentException) {
                    throw XessLoadException("Could not load $absolute", cause)
                } catch (cause: UnsatisfiedLinkError) {
                    throw XessLoadException("Could not load $absolute", cause)
                }
                val linker = Linker.nativeLinker()
                val handles = Array(functions.size) { index ->
                    val entry = functions[index]
                    val target = table.find(entry.name).orElseThrow {
                        XessLoadException("Missing symbol ${entry.name} in $absolute")
                    }
                    linker.downcallHandle(target, descriptor(entry))
                }
                return IntelOptionalLibrary(absolute, scope, handles)
            } catch (failure: Throwable) {
                scope.close()
                throw failure
            }
        }
    }
}

internal class IntelOptionalContext(
    private val library: IntelOptionalLibrary,
    val storage: Arena,
    val handle: MemorySegment,
    val deviceAddress: Long,
    val creationStatus: Int,
) {
    private var logger: XessLogger? = null
    var closed = false
        private set

    fun requireOpen() {
        library.requireOpen()
        check(!closed) { "${library.path.fileName} context is closed" }
        logger?.checkFailure()
    }

    fun logging(listener: ((XessLogLevel, String) -> Unit)?, register: (XessLogger) -> Int): Int {
        requireOpen()
        if (listener == null) {
            logger?.listener = null
            return 0
        }
        val target = logger ?: XessLogger().also { logger = it }
        val previous = target.listener
        target.listener = listener
        try {
            return register(target)
        } catch (failure: Throwable) {
            target.listener = previous
            throw failure
        }
    }

    fun close(destroy: () -> Unit) {
        library.requireOwner()
        if (closed) return
        logger?.requireOutsideCallback()
        destroy()
        closed = true
        library.released()
        storage.close()
        logger?.close()
    }
}
