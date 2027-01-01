package net.echonolix.caelum.mdbx

import net.echonolix.caelum.APIHelper.`_$OMNI_SEGMENT$_`
import net.echonolix.caelum.NChar
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.mdbx.functions.*
import net.echonolix.caelum.mdbx.consts.*
import net.echonolix.caelum.mdbx.structs.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

/** Platform-thread-confined transaction. Closing an unfinished writer rolls it back. */
public class MdbxTransaction internal constructor(
    private val environment: MdbxEnvironment,
    private val handle: NPointer<MDBX_txn>,
    public val readOnly: Boolean,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private var finished = false
    private val tables = HashMap<String?, MdbxTable>()

    internal fun ensureActive(write: Boolean = false) {
        check(Thread.currentThread() === owner) { "Transaction belongs to another thread" }
        check(!finished) { "Transaction is finished" }
        check(!write || !readOnly) { "Cannot write in a read-only transaction" }
    }

    /** Native transaction snapshot high-water used pages, including MVCC/GC retained space.
     * Does not scan the reader table or estimate bytes from values/file length. */
    public fun usage(): MdbxUsage {
        ensureActive()
        return Arena.ofConfined().use { arena ->
            val used = arena.allocate(ValueLayout.JAVA_LONG)
            val file = arena.allocate(ValueLayout.JAVA_LONG)
            val page = arena.allocate(ValueLayout.JAVA_INT)
            checked("caelum_mdbx_usage", caelum_mdbx_usage(handle,
                NPointer(used.address()), NPointer(file.address()), NPointer(page.address())))
            MdbxUsage(used.get(ValueLayout.JAVA_LONG, 0), file.get(ValueLayout.JAVA_LONG, 0), page.get(ValueLayout.JAVA_INT, 0))
        }
    }

    /** Returns a transaction-scoped table; null denotes the unnamed table. Asking for it again returns the same object
     * without a native call. After a failed call the next request opens the table again, which reports a transaction
     * that the failure has broken. */
    public fun table(name: String? = null, create: Boolean = false): MdbxTable {
        ensureActive(create)
        tables[name]?.let { return it }
        require(name == null || '\u0000' !in name) { "Table name contains NUL" }
        return Arena.ofConfined().use { arena ->
            val output = arena.allocate(ValueLayout.JAVA_INT)
            val nativeName = NPointer<NChar>(name?.let { arena.allocateFrom(it).address() } ?: 0)
            checked("mdbx_dbi_open", mdbx_dbi_open(handle, nativeName, if (create) MDBX_CREATE.toUInt() else 0u, NPointer(output.address())))
            MdbxTable(this, output.get(ValueLayout.JAVA_INT, 0).toUInt())
        }.also { tables[name] = it }
    }

    /** Commits and consumes this handle, including on native commit failure. */
    public fun commit() {
        ensureActive()
        finish("mdbx_txn_commit_ex", mdbx_txn_commit_ex(handle, NPointer(0)))
    }

    /** Aborts and consumes this handle; idempotent after commit/abort. */
    override fun close() {
        check(Thread.currentThread() === owner) { "Transaction belongs to another thread" }
        if (finished) return
        finish("mdbx_txn_abort_ex", mdbx_txn_abort_ex(handle, NPointer(0)))
    }

    private fun finish(operation: String, code: Int) {
        // Upstream retains the handle only for THREAD_MISMATCH; never abort an
        // already-consumed handle on another failure.
        if (code != MDBX_THREAD_MISMATCH) {
            finished = true
            environment.released()
        }
        checkMdbx(operation, code)
    }

    private fun checked(operation: String, code: Int) {
        if (code != 0) tables.clear()
        checkMdbx(operation, code)
    }

    internal fun get(dbi: UInt, key: ByteArray, maxValueBytes: Int): ByteArray? {
        ensureActive()
        require(maxValueBytes >= 0)
        return MdbxArguments.withKey(key) { nativeKey, data ->
            val result = mdbx_get(handle, dbi, nativeKey, data)
            if (result == MDBX_NOTFOUND) return null
            checked("mdbx_get", result)
            val size = data.iov_len
            check(size in 0..maxValueBytes.toLong()) { "Value exceeds copy limit $maxValueBytes: $size" }
            // Copy before any update or txn termination can invalidate mmap data.
            copyValue(data)
        }
    }

    internal fun put(dbi: UInt, key: ByteArray, data: ByteArray, noOverwrite: Boolean) {
        ensureActive(write = true)
        MdbxArguments.withKey(key) { nativeKey, target ->
            target.iov_base = NPointer<NChar>(0)
            target.iov_len = data.size.toLong()
            val flags = MDBX_RESERVE or if (noOverwrite) MDBX_NOOVERWRITE else 0
            checked("mdbx_put", mdbx_put(handle, dbi, nativeKey, target, flags.toUInt()))
            // These tables are ordinary, non-DUPSORT tables. Fill the entire reservation
            // before another update or transaction exit; never expose its borrowed address.
            // NOOVERWRITE failure returns the existing value: check before touching it.
            forEachCopyChunk(data.size) { start, bytes ->
                MemorySegment.copy(data, start, `_$OMNI_SEGMENT$_`, ValueLayout.JAVA_BYTE, target.iov_base._address + start, bytes)
            }
        }
    }

    internal fun delete(dbi: UInt, key: ByteArray): Boolean {
        ensureActive(write = true)
        return MdbxArguments.withKey(key) { nativeKey, _ ->
            val result = mdbx_del(handle, dbi, nativeKey, NPointer(0))
            if (result == MDBX_NOTFOUND) false else {
                checked("mdbx_del", result)
                true
            }
        }
    }

    internal fun scanPrefix(dbi: UInt, prefix: ByteArray, limit: Int, after: ByteArray?,
                            maxKeyBytes: Int, maxValueBytes: Int, maxTotalBytes: Long): List<MdbxEntry> {
        ensureActive()
        require(maxKeyBytes >= 0 && maxValueBytes >= 0 && maxTotalBytes >= 0)
        require(prefix.size <= maxKeyBytes && (after == null || after.size <= maxKeyBytes))
        require(limit in 1..4096) { "Scan limit must be in 1..4096" }
        require(after == null || after.size >= prefix.size && prefix.indices.all { after[it] == prefix[it] }) {
            "Continuation must belong to the requested prefix"
        }
        return Arena.ofConfined().use { arena ->
            val output = arena.allocate(ValueLayout.ADDRESS)
            checked("mdbx_cursor_open", mdbx_cursor_open(handle, dbi, NPointer(output.address())))
            val cursor = NPointer<MDBX_cursor>(output.get(ValueLayout.ADDRESS, 0).address())
            try {
                val key = value(arena, after ?: prefix)
                val data = NPointer<MDBX_val>(arena.allocate(MDBX_val.layout).address())
                var operation = if (prefix.isEmpty() && after == null) MDBX_FIRST else MDBX_SET_RANGE
                val entries = ArrayList<MdbxEntry>()
                var copiedBytes = 0L
                while (entries.size < limit) {
                    val code = mdbx_cursor_get(cursor, key, data, operation)
                    if (code == MDBX_NOTFOUND) break
                    checked("mdbx_cursor_get", code)
                    operation = MDBX_NEXT
                    check(key.iov_len in 0..maxKeyBytes.toLong()) { "Key exceeds copy limit $maxKeyBytes: ${key.iov_len}" }
                    check(key.iov_len <= maxTotalBytes - copiedBytes) { "Scan exceeds total copy limit $maxTotalBytes" }
                    val copiedKey = copyValue(key)
                    if (copiedKey.size < prefix.size || prefix.indices.any { copiedKey[it] != prefix[it] }) break
                    if (after != null && copiedKey.contentEquals(after)) continue
                    check(data.iov_len in 0..maxValueBytes.toLong()) { "Value exceeds copy limit $maxValueBytes: ${data.iov_len}" }
                    val entryBytes = key.iov_len + data.iov_len
                    check(entryBytes <= maxTotalBytes - copiedBytes) { "Scan exceeds total copy limit $maxTotalBytes" }
                    entries.add(MdbxEntry(copiedKey, copyValue(data)))
                    copiedBytes += entryBytes
                }
                entries
            } finally { mdbx_cursor_close(cursor) }
        }
    }

    private fun copyValue(value: NPointer<MDBX_val>): ByteArray {
        val size = value.iov_len
        check(size in 0..Int.MAX_VALUE.toLong()) { "Value too large for ByteArray: $size" }
        return ByteArray(size.toInt()).also {
            forEachCopyChunk(it.size) { start, bytes ->
                MemorySegment.copy(`_$OMNI_SEGMENT$_`, ValueLayout.JAVA_BYTE, value.iov_base._address + start, it, start, bytes)
            }
        }
    }

    private fun value(arena: Arena, bytes: ByteArray): NPointer<MDBX_val> {
        val storage = arena.allocate(bytes.size.toLong().coerceAtLeast(1))
        storage.asSlice(0, bytes.size.toLong()).copyFrom(MemorySegment.ofArray(bytes))
        val result = NPointer<MDBX_val>(arena.allocate(MDBX_val.layout).address())
        result.iov_base = NPointer<NChar>(storage.address())
        result.iov_len = bytes.size.toLong()
        return result
    }
}

/** A compiled copy of an array reaches no safepoint before its end, and every thread of the process waits for it there.
 * [copy] takes at most this many bytes at a time, so that the loop around it lets a safepoint in. */
internal const val MAX_COPY_BYTES = 256 * 1024

internal inline fun forEachCopyChunk(size: Int, copy: (start: Int, bytes: Int) -> Unit) {
    var start = 0
    while (start < size) {
        val bytes = minOf(size - start, MAX_COPY_BYTES)
        copy(start, bytes)
        start += bytes
    }
}

/** Native memory for the key and value arguments of one call. A thread keeps one, so a call allocates nothing.
 * The native functions here never call back, so a call cannot start inside another. */
private class MdbxArguments {
    private val memory = Arena.ofAuto().allocate(KEY_OFFSET + KEY_BYTES, 8)

    companion object {
        private const val KEY_OFFSET = 32L
        /** Longer keys take their own allocation. */
        private const val KEY_BYTES = 480L
        private val current = ThreadLocal.withInitial(::MdbxArguments)

        /** The second argument is for a value. It holds whatever the last call left. */
        inline fun <R> withKey(bytes: ByteArray, call: (NPointer<MDBX_val>, NPointer<MDBX_val>) -> R): R {
            val start = current.get().memory.address()
            val key = NPointer<MDBX_val>(start)
            key.iov_len = bytes.size.toLong()
            if (bytes.size > KEY_BYTES) Arena.ofConfined().use { arena ->
                val storage = arena.allocate(bytes.size.toLong()).copyFrom(MemorySegment.ofArray(bytes))
                key.iov_base = NPointer<NChar>(storage.address())
                return call(key, NPointer(start + MDBX_val.layout.byteSize()))
            }
            key.iov_base = NPointer<NChar>(start + KEY_OFFSET)
            MemorySegment.copy(bytes, 0, `_$OMNI_SEGMENT$_`, ValueLayout.JAVA_BYTE, start + KEY_OFFSET, bytes.size)
            return call(key, NPointer(start + MDBX_val.layout.byteSize()))
        }
    }
}

/** Valid only while its owning transaction is active. Returned values are owned copies. */
public class MdbxTable internal constructor(private val transaction: MdbxTransaction, private val dbi: UInt) {
    /** Missing keys return null; empty values return an empty array. */
    public fun get(key: ByteArray): ByteArray? = transaction.get(dbi, key, Int.MAX_VALUE)
    /** Rejects a larger stored value before allocating/copying any value bytes. */
    public fun get(key: ByteArray, maxValueBytes: Int): ByteArray? = transaction.get(dbi, key, maxValueBytes)
    public fun put(key: ByteArray, value: ByteArray, noOverwrite: Boolean = false): Unit =
        transaction.put(dbi, key, value, noOverwrite)
    public fun delete(key: ByteArray): Boolean = transaction.delete(dbi, key)
    /** Binary lexicographic prefix scan; exclusive continuation, bounded count, no borrowed mmap views.
     * Intended for ordinary non-DUPSORT/non-integer-key tables, as created by [MdbxTransaction.table].
     */
    public fun scanPrefix(prefix: ByteArray, limit: Int = 256, after: ByteArray? = null): List<MdbxEntry> =
        transaction.scanPrefix(dbi, prefix, limit, after, Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE)
    /** Copy limits are checked on native lengths before key/value allocation. On limit failure the
     * entire scan throws and closes its cursor; use a smaller count limit for a smaller batch.
     */
    public fun scanPrefix(prefix: ByteArray, limit: Int = 256, after: ByteArray? = null,
                          maxKeyBytes: Int, maxValueBytes: Int, maxTotalBytes: Long): List<MdbxEntry> =
        transaction.scanPrefix(dbi, prefix, limit, after, maxKeyBytes, maxValueBytes, maxTotalBytes)
}

/** Owned copies; valid after cursor/transaction/environment close. */
public data class MdbxEntry(public val key: ByteArray, public val value: ByteArray)

/** Upstream txn_space_used is the extent through the last used database page.
 * Deleted pages can remain here until native GC/tail reclamation; this is not live payload size. */
public data class MdbxUsage(public val usedBytes: Long, public val fileBytes: Long, public val pageSize: Int) {
    init { require(pageSize > 0 && usedBytes >= 0 && usedBytes % pageSize == 0L && fileBytes >= usedBytes) }
    public val usedPages: Long get() = usedBytes / pageSize
}
