package net.echonolix.caelum.xess

import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.invoke.MethodHandles
import java.util.concurrent.atomic.AtomicReference

internal class XessLogger : AutoCloseable {
    private val arena = Arena.ofShared()
    private val failure = AtomicReference<Throwable?>()
    @Volatile
    private var delivering: Thread? = null

    @Volatile
    var listener: ((XessLogLevel, String) -> Unit)? = null

    private val receiver by lazy {
        MethodHandles.lookup().findVirtual(javaClass, "receive", XessRaw.LOG_CALLBACK_DESCRIPTOR.toMethodType()).bindTo(this)
    }

    val stub: MemorySegment by lazy {
        Linker.nativeLinker().upcallStub(receiver, XessRaw.LOG_CALLBACK_DESCRIPTOR, arena)
    }

    // The managed FG listener captures its user data. Its C stub still takes the third pointer.
    val fgStub: MemorySegment by lazy {
        val target = MethodHandles.dropArguments(receiver, 2, MemorySegment::class.java)
        Linker.nativeLinker().upcallStub(target, XefgRaw.LOG_CALLBACK_DESCRIPTOR, arena)
    }

    // The dispatcher may log on several threads, and the message expires when this method returns.
    @Synchronized
    @Suppress("unused")
    private fun receive(message: MemorySegment, level: Int) {
        try {
            val target = listener ?: return
            check(message.address() != 0L) { "XeSS supplied a null log message" }
            delivering = Thread.currentThread()
            target(XessLogLevel.fromNativeData(level), message.reinterpret(Long.MAX_VALUE).getString(0))
        } catch (cause: Throwable) {
            failure.compareAndSet(null, cause)
        } finally {
            delivering = null
        }
    }

    fun requireOutsideCallback() {
        check(delivering !== Thread.currentThread()) { "Do not re-enter an XeSS context from its logging callback" }
    }

    fun checkFailure() {
        requireOutsideCallback()
        failure.getAndSet(null)?.let { throw IllegalStateException("XeSS logging callback failed", it) }
    }

    // Called after xessDestroyContext has stopped the producer. Wait for any active listener.
    @Synchronized
    override fun close() {
        listener = null
        arena.close()
        checkFailure()
    }
}
