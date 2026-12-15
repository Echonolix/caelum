@file:OptIn(net.echonolix.caelum.UnsafeAPI::class)

package net.echonolix.caelum.upscaling.vulkan

import net.echonolix.caelum.*
import net.echonolix.caelum.upscaling.*
import net.echonolix.caelum.upscaling.scene.*
import net.echonolix.caelum.vulkan.*
import net.echonolix.caelum.vulkan.enums.*
import net.echonolix.caelum.vulkan.flags.*
import net.echonolix.caelum.vulkan.handles.*
import net.echonolix.caelum.vulkan.structs.*
import net.echonolix.caelum.glfw.functions.*
import net.echonolix.caelum.glfw.structs.GLFWWindow
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.atomic.AtomicReference

internal const val VK_1_3 = 0x00403000
internal const val TIMEOUT = 30_000_000_000L

internal fun <T : NType> MemorySegment.pointer(): NPointer<T> = NPointer(address())
internal fun Arena.text(value: String): NPointer<NChar> = allocateFrom(value).pointer()
internal fun NPointer<NChar>.utf8(bytes: Long = 256): String = MemorySegment.ofAddress(_address).reinterpret(bytes).getString(0)
internal fun Arena.names(names: Collection<String>): NPointer<NPointer<NChar>> {
    if (names.isEmpty()) return nullptr()
    val array = allocate(ADDRESS, names.size.toLong())
    for ((i, text) in names.withIndex()) array.setAtIndex(ADDRESS, i.toLong(), allocateFrom(text))
    return array.pointer()
}

internal fun Arena.u32(value: Int = 0): NPointer<NUInt32> = allocateFrom(JAVA_INT, value).pointer()
internal fun <H : VkHandle<H>> Arena.handle(value: H): NPointer<H> = allocateFrom(JAVA_LONG, value.nativeValue).pointer()
internal fun Arena.indexes(vararg values: Int): MemorySegment {
    val result = allocate(JAVA_INT, values.size.toLong())
    MemorySegment.copy(values, 0, result, JAVA_INT, 0L, values.size)
    return result
}

internal fun <T : VkStruct<T>> Arena.struct(type: T, init: NValue<T>.() -> Unit = {}): NValue<T> =
    type.allocate(asAllocateScope()).apply(init)

internal fun <T : VkStruct<T>> Arena.array(type: T, count: Int): NArray<T> =
    type.allocate(asAllocateScope(), count.toLong())

internal fun Arena.extensions(loader: VkLoader, device: VkPhysicalDevice? = null, layer: String? = null): Set<String> {
    val count = u32()
    fun query(out: NPointer<VkExtensionProperties>?) {
        if (device == null) loader.enumerateInstanceExtensionProperties(layer?.let { text(it) }, count, out).getOrThrow()
        else device.enumerateDeviceExtensionProperties(null, count, out).getOrThrow()
    }
    query(null)
    if (count.value == 0u) return emptySet()
    val properties = array(VkExtensionProperties, count.value.toInt())
    query(properties.ptr())
    return (0 until count.value.toInt()).mapTo(linkedSetOf()) { properties[it.toLong()].extensionName.utf8() }
}

internal fun requireExtensions(available: Set<String>, requested: Collection<String>) {
    val absent = requested - available
    if (absent.isNotEmpty()) throw Unsupported("Unavailable Vulkan extensions $absent")
}

internal fun checkVk(operation: String, code: Int, allowSuboptimal: Boolean = false): VkResult {
    val result = VkResult.fromNativeData(code)
    if (result == VkResult.VK_SUCCESS || (allowSuboptimal && result == VkResult.VK_SUBOPTIMAL_KHR)) return result
    error("$operation returned $result ($code)")
}

internal class GlfwSurface(life: Lifetime, private val options: Options, evidence: Evidence, gipa: MemorySegment?) {
    val window: NPointer<GLFWWindow>
    val extensions: Set<String>
    private var view = options.view
    private var caption = "Caelum · Vulkan"

    init {
        System.load(evidence.binary("glfw", environment("CAELUM_GLFW_DLL")).toString())
        if (gipa != null) {
            glfwInitVulkanLoader(gipa.pointer())
            life.defer { glfwInitVulkanLoader(nullptr()) }
        }
        check(glfwInit() != 0) { "glfwInit failed" }
        life.defer { glfwTerminate() }
        if (glfwVulkanSupported() == 0) throw Unavailable("GLFW cannot find Vulkan")
        glfwWindowHint(0x00022001, 0) // CLIENT_API = NO_API
        glfwWindowHint(0x00020004, if (options.hidden) 0 else 1) // VISIBLE
        glfwWindowHint(0x00020003, 0) // RESIZABLE, resize is scripted
        window = glfwCreateWindow(options.initial.width, options.initial.height, life.arena.text(caption), nullptr(), nullptr())
        check(window._address != 0L) { "glfwCreateWindow failed" }
        life.defer { glfwDestroyWindow(window) }
        val count = life.arena.u32()
        val strings = glfwGetRequiredInstanceExtensions(count)
        check(strings._address != 0L && count.value in 1u..64u)
        val pointers = MemorySegment.ofAddress(strings._address).reinterpret(count.value.toLong() * ADDRESS.byteSize())
        extensions = (0 until count.value.toInt()).mapTo(linkedSetOf()) {
            pointers.getAtIndex(ADDRESS, it.toLong()).reinterpret(256).getString(0)
        }
    }

    fun nativeWindow(): MemorySegment {
        val query = APIHelper.downcallHandleOf("glfwGetWin32Window", FunctionDescriptor.of(ADDRESS, ADDRESS))!!
        return query.invokeExact(MemorySegment.ofAddress(window._address)) as MemorySegment
    }

    fun resize(size: Size) {
        glfwSetWindowSize(window, size.width, size.height)
        glfwPollEvents()
    }

    fun title(value: String) {
        caption = value
        Arena.ofConfined().use { glfwSetWindowTitle(window, it.text("$caption · $view")) }
    }

    fun closeRequested(): Boolean {
        glfwPollEvents()
        return glfwWindowShouldClose(window) != 0 || (!options.hidden && glfwGetKey(window, 256) != 0)
    }

    fun selectedView(): View {
        if (!options.hidden) {
            for (candidate in View.entries) {
                if (glfwGetKey(window, 49 + candidate.ordinal) != 0 && candidate != view) {
                    view = candidate
                    title(caption)
                }
            }
        }
        return view
    }
}

/** Driver callbacks may arrive on other threads. Keep their arena through
 * vkDestroyInstance, and never let an exception escape an upcall. */
internal class Validation(life: Lifetime, private val evidence: Evidence) {
    private val arena = life.own(Arena.ofShared())
    private val failure = AtomicReference<Throwable?>()
    private val callback = Linker.nativeLinker().upcallStub(
        MethodHandles.lookup().findVirtual(Validation::class.java, "message", MethodType.methodType(
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            MemorySegment::class.java, MemorySegment::class.java,
        )).bindTo(this), FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS), arena,
    )

    init {
        life.defer { failure.get()?.let { throw it } }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun message(severity: Int, type: Int, data: MemorySegment, user: MemorySegment): Int {
        try {
            val info = data.pointer<VkDebugUtilsMessengerCallbackDataEXT>()
            val text = info.pMessage.utf8(65536)
            evidence.validation("Vulkan [$severity/$type] $text", severity and 0x1000 != 0, severity and 0x100 != 0)
        } catch (e: Throwable) {
            failure.compareAndSet(null, e)
        }
        return 0
    }

    fun createInfo(): NValue<VkDebugUtilsMessengerCreateInfoEXT> = arena.struct(VkDebugUtilsMessengerCreateInfoEXT) {
        messageSeverity = VkDebugUtilsMessageSeverityFlagsEXT(0x1100)
        messageType = VkDebugUtilsMessageTypeFlagsEXT(7)
        pfnUserCallback = callback.pointer()
    }
}
