package net.echonolix.caelum.upscaling

import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.nio.charset.StandardCharsets.UTF_16LE
import java.nio.file.Path

/** Windows SDK winver.h and verrsrc.h. The PE file version and the SDK's own API version can differ. */
internal fun fileVersion(path: Path): String? = Arena.ofConfined().use { arena ->
    if (!System.getProperty("os.name").startsWith("Windows")) return null
    val library = SymbolLookup.libraryLookup(Path.of(System.getenv("SystemRoot"), "System32", "version.dll"), arena)
    fun method(name: String, vararg args: MemoryLayout) = Linker.nativeLinker().downcallHandle(
        library.find(name).orElseThrow(), FunctionDescriptor.of(JAVA_INT, *args),
    )
    val file = arena.allocateFrom(path.toString(), UTF_16LE)
    val size = method("GetFileVersionInfoSizeW", ADDRESS, ADDRESS).invokeExact(file, MemorySegment.NULL) as Int
    if (size <= 0) return null
    val block = arena.allocate(size.toLong(), 4)
    val read = method("GetFileVersionInfoW", ADDRESS, JAVA_INT, JAVA_INT, ADDRESS)
    if (read.invokeExact(file, 0, size, block) as Int == 0) return null
    val address = arena.allocate(ADDRESS)
    val length = arena.allocate(JAVA_INT)
    val query = method("VerQueryValueW", ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    if (query.invokeExact(block, arena.allocateFrom("\\", UTF_16LE), address, length) as Int == 0) return null
    // The first four DWORDs of VS_FIXEDFILEINFO are signature, structure version, file MS and file LS.
    val offset = address.get(ADDRESS, 0).address() - block.address()
    if (length.get(JAVA_INT, 0) < 16 || offset !in 0..(block.byteSize() - 16)) return null
    if (block.get(JAVA_INT_UNALIGNED, offset).toUInt() != 0xfeef04bdu) return null
    val ms = block.get(JAVA_INT_UNALIGNED, offset + 8)
    val ls = block.get(JAVA_INT_UNALIGNED, offset + 12)
    "${ms ushr 16}.${ms and 65535}.${ls ushr 16}.${ls and 65535}"
}
