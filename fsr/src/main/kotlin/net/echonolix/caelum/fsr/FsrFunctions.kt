package net.echonolix.caelum.fsr

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.fsr.handles.FfxContextCell
import net.echonolix.caelum.fsr.structs.FfxAllocationCallbacks
import net.echonolix.caelum.fsr.structs.FfxApiHeader
import net.echonolix.caelum.nullptr
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/**
 * The 5 ffx_api.h exports for one loaded DLL. Context arguments in these calls are
 * addresses of an ffxContext cell (void**), never the void* stored in that cell.
 * The caller owns raw contexts, chains, allocation callbacks and fences. Destroy
 * every raw context using this same table before closing its runtime.
 */
public class FsrFunctions internal constructor(
    private val runtime: FsrRuntime,
    lookup: SymbolLookup,
) {
    public companion object {
        public val CREATE_CONTEXT: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
        public val DESTROY_CONTEXT: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
        public val CONFIGURE: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
        public val QUERY: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
        public val DISPATCH: FunctionDescriptor = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)
    }

    private val createContext = lookup.resolve("ffxCreateContext", CREATE_CONTEXT)
    private val destroyContext = lookup.resolve("ffxDestroyContext", DESTROY_CONTEXT)
    private val configure = lookup.resolve("ffxConfigure", CONFIGURE)
    private val query = lookup.resolve("ffxQuery", QUERY)
    private val dispatch = lookup.resolve("ffxDispatch", DISPATCH)

    /** Sole entry for an SDK-owned FG callback. The proxy retains the shared cell until drained. */
    internal fun dispatchGeneratedFrame(context: MemorySegment, desc: MemorySegment): Int =
        dispatch.invokeExact(context, desc) as Int

    /** Allocates a zeroed void** in [arena]. Keep the arena live until successful destruction. */
    public fun allocateContextCell(arena: Arena): FfxContextCell {
        runtime.requireOpen()
        return FfxContextCell(this, arena.allocate(ADDRESS))
    }

    public fun ffxCreateContext(
        context: FfxContextCell,
        desc: NPointer<FfxApiHeader>,
        memCb: NPointer<FfxAllocationCallbacks> = nullptr(),
    ): UInt {
        val cell = context.checked(this, false)
        cell.set(ADDRESS, 0L, MemorySegment.NULL)
        val status = ffxCreateContext(cell, desc.segment, memCb.segment)
        if (status == 0u && cell.get(ADDRESS, 0).address() != 0L) {
            context.callbacks = memCb
            runtime.acquired()
        }
        return status
    }

    public fun ffxDestroyContext(context: FfxContextCell): UInt {
        val cell = context.checked(this, true)
        val status = ffxDestroyContext(cell, context.callbacks!!.segment)
        if (status == 0u) {
            context.callbacks = null
            runtime.released()
        }
        return status
    }

    public fun ffxQuery(context: FfxContextCell?, desc: NPointer<FfxApiHeader>): UInt =
        ffxQuery(context?.checked(this, true) ?: MemorySegment.NULL, desc.segment)

    public fun ffxConfigure(context: FfxContextCell?, desc: NPointer<FfxApiHeader>): UInt =
        ffxConfigure(context?.checked(this, true) ?: MemorySegment.NULL, desc.segment)

    public fun ffxDispatch(context: FfxContextCell, desc: NPointer<FfxApiHeader>): UInt =
        ffxDispatch(context.checked(this, true), desc.segment)

    private fun SymbolLookup.resolve(name: String, descriptor: FunctionDescriptor): MethodHandle {
        val address = find(name).orElseThrow {
            UnsatisfiedLinkError("${runtime.loaderPath} does not export $name")
        }
        return Linker.nativeLinker().downcallHandle(address, descriptor)
    }

    public fun ffxCreateContext(
        context: MemorySegment, desc: MemorySegment, memCb: MemorySegment = MemorySegment.NULL,
    ): UInt {
        return runtime.call { createContext.invokeExact(context, desc, memCb) as Int }
    }

    public fun ffxDestroyContext(context: MemorySegment, memCb: MemorySegment = MemorySegment.NULL): UInt {
        return runtime.call { destroyContext.invokeExact(context, memCb) as Int }
    }

    public fun ffxConfigure(context: MemorySegment, desc: MemorySegment): UInt {
        return runtime.call { configure.invokeExact(context, desc) as Int }
    }

    public fun ffxQuery(context: MemorySegment, desc: MemorySegment): UInt {
        return runtime.call { query.invokeExact(context, desc) as Int }
    }

    public fun ffxDispatch(context: MemorySegment, desc: MemorySegment): UInt {
        return runtime.call { dispatch.invokeExact(context, desc) as Int }
    }
}
