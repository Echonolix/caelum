package net.echonolix.caelum.xess

import net.echonolix.caelum.NPointer
import net.echonolix.caelum.dxgi.com.*
import net.echonolix.caelum.xess.structs.*
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandles
import java.nio.file.Path
import java.util.Optional

/** No native driver can receive these handles. Every address resolves inside this fixture. */
internal class XessStubs : AutoCloseable {
    val arena: Arena = Arena.ofShared()
    private val linker = Linker.nativeLinker()
    private val methods = MethodHandles.lookup()
    private val context = arena.allocate(8)
    private val libraryState = arena.allocate(XessD3D12InitParams.layout)
    private val vkState = arena.allocate(XessVkInitParams.layout)
    private val d3dFrame = arena.allocate(XessD3D12ExecuteParams.layout)
    private val vkFrame = arena.allocate(XessVkExecuteParams.layout)
    val d3d = NPointer<XessD3D12ExecuteParams>(d3dFrame.address())
    val vk = NPointer<XessVkExecuteParams>(vkFrame.address())
    val symbols = mutableListOf<String>()
    var versionCode = 0
    var createCode = 0
    var returnNullContext = false
    var destroyCode = 0
    var initCode = 0
    var driverCode = 0
    var pipelineCode = 0
    var executeCode = 0
    var destroyCount = 0
    var createCount = 0
    var initCount = 0
    var executeCount = 0
    var builds = 0
    var blocking = false
    var builtFlags = 0
    var legacy = false
    var lookupCount = 0
    var releaseCount = 0
    var unexpectedOut = false
    var head = 0L
    var callback: MemorySegment = MemorySegment.NULL
    var frameAddress = 0L
    private var jitterX = 1f
    private var jitterY = 1f
    private var velocityX = 1f
    private var velocityY = 1f
    private var exposure = 1f
    private var mask = 1f
    val extensions = arena.allocate(ADDRESS, 2).also {
        it.setAtIndex(ADDRESS, 0, arena.allocateFrom("VK_sample_one"))
        it.setAtIndex(ADDRESS, 1, arena.allocateFrom("VK_sample_two"))
    }

    fun open(vararg hidden: XessFunction): XessRuntime = XessRuntime.open(Path.of("stub")) { runtimeArena ->
        SymbolLookup { name ->
            symbols += name
            val function = XessFunction.valueOf(name)
            if (function in hidden) Optional.empty()
            else Optional.of(stub(name, function.descriptor, runtimeArena))
        }
    }

    private fun stub(name: String, descriptor: FunctionDescriptor, scope: Arena = arena): MemorySegment {
        val method = methods.findVirtual(javaClass, name, descriptor.toMethodType())
        return linker.upcallStub(method.bindTo(this), descriptor, scope)
    }

    // IUnknown::QueryInterface, Release and ID3D12DeviceChild::GetDevice are the only slots used.
    private val vtable = arena.allocate(ADDRESS, 8).also {
        it.setAtIndex(ADDRESS, 0, stub("deviceOf", ComPtr.QUERY_INTERFACE_DESCRIPTOR))
        it.setAtIndex(ADDRESS, 2, stub("release", ComPtr.REFERENCE_COUNT_DESCRIPTOR))
        it.setAtIndex(ADDRESS, 7, stub("deviceOf", ComPtr.QUERY_INTERFACE_DESCRIPTOR))
    }

    fun com(name: String = "ID3D12Device", owner: ComRef<*>? = null): ComRef<IUnknown> {
        val obj = arena.allocate(ADDRESS, 2)
        obj.setAtIndex(ADDRESS, 0, vtable)
        obj.setAtIndex(ADDRESS, 1, owner?.segment ?: obj)
        return ComRef.borrow(obj, ComInterface(name, ComInterfaces.IUNKNOWN.iid, 8))
    }

    fun deviceOf(self: MemorySegment, iid: MemorySegment, output: MemorySegment): Int {
        lookupCount++
        output.storeAddress(self.reinterpret(16).getAtIndex(ADDRESS, 1))
        return 0
    }

    fun release(self: MemorySegment): Int {
        releaseCount++
        return 1
    }

    private fun MemorySegment.storeAddress(value: MemorySegment) {
        val cell = reinterpret(ADDRESS.byteSize())
        if (cell.get(ADDRESS, 0).address() != 0L) unexpectedOut = true
        cell.set(ADDRESS, 0, value)
    }

    private fun MemorySegment.storeFloat(value: Float) {
        val cell = reinterpret(JAVA_FLOAT.byteSize())
        if (cell.get(JAVA_FLOAT, 0) != 0f) unexpectedOut = true
        cell.set(JAVA_FLOAT, 0, value)
    }

    fun xessGetVersion(out: MemorySegment): Int {
        val value = NPointer<XessVersionInfo>(out.address())
        if (value.reserved != 0.toUShort()) unexpectedOut = true
        value.major = 2u
        value.minor = 5u
        value.patch = 0xfedcu
        return versionCode
    }

    fun xessGetIntelXeFXVersion(context: MemorySegment, out: MemorySegment): Int = xessGetVersion(out)

    fun xessGetProperties(context: MemorySegment, output: MemorySegment, result: MemorySegment): Int {
        val props = NPointer<XessPropertiesInfo>(result.address())
        props.requiredDescriptorCount = 17u
        props.tempBufferHeapSize = 0xfedcba9876543210uL
        props.tempTextureHeapSize = 0x12345678abcdefffuL
        return 0
    }

    fun xessGetInputResolution(context: MemorySegment, output: MemorySegment, quality: Int, input: MemorySegment): Int {
        val size = NPointer<Xess2D>(output.address())
        NPointer<Xess2D>(input.address()).setSize(size.x.toInt() / 2, size.y.toInt() / 2)
        return if (quality == XessQuality.QUALITY.value) 0 else -4
    }

    fun xessGetOptimalInputResolution(
        context: MemorySegment, output: MemorySegment, quality: Int,
        optimal: MemorySegment, minimum: MemorySegment, maximum: MemorySegment,
    ): Int {
        NPointer<Xess2D>(minimum.address()).setSize(21, 19)
        NPointer<Xess2D>(maximum.address()).setSize(301, 193)
        return xessGetInputResolution(context, output, quality, optimal)
    }

    fun xessSetJitterScale(context: MemorySegment, x: Float, y: Float): Int {
        jitterX = x
        jitterY = y
        return 0
    }

    fun xessGetJitterScale(context: MemorySegment, x: MemorySegment, y: MemorySegment): Int {
        x.storeFloat(jitterX)
        y.storeFloat(jitterY)
        return 0
    }

    fun xessSetVelocityScale(context: MemorySegment, x: Float, y: Float): Int {
        velocityX = x
        velocityY = y
        return 0
    }

    fun xessGetVelocityScale(context: MemorySegment, x: MemorySegment, y: MemorySegment): Int {
        x.storeFloat(velocityX)
        y.storeFloat(velocityY)
        return 0
    }

    fun xessSetExposureMultiplier(context: MemorySegment, scale: Float): Int {
        exposure = scale
        return 0
    }

    fun xessGetExposureMultiplier(context: MemorySegment, value: MemorySegment): Int {
        value.storeFloat(exposure)
        return 0
    }

    fun xessSetMaxResponsiveMaskValue(context: MemorySegment, value: Float): Int {
        mask = value
        return 0
    }

    fun xessGetMaxResponsiveMaskValue(context: MemorySegment, value: MemorySegment): Int {
        value.storeFloat(mask)
        return 0
    }

    fun xessSetLoggingCallback(context: MemorySegment, level: Int, stub: MemorySegment): Int {
        callback = stub
        return 0
    }

    fun log(text: String, level: XessLogLevel = XessLogLevel.INFO) {
        val function = linker.downcallHandle(callback, XessRaw.LOG_CALLBACK_DESCRIPTOR)
        Arena.ofConfined().use { local ->
            val message = local.allocateFrom(text)
            function.invokeExact(message, level.value)
            message.fill(0)
        }
    }

    fun xessIsOptimalDriver(context: MemorySegment): Int = driverCode
    fun xessGetPipelineBuildStatus(context: MemorySegment): Int = pipelineCode

    fun xessForceLegacyScaleFactors(context: MemorySegment, force: Boolean): Int {
        legacy = force
        return 0
    }

    fun xessD3D12CreateContext(device: MemorySegment, output: MemorySegment): Int {
        createCount++
        output.storeAddress(if (returnNullContext) MemorySegment.NULL else context)
        return createCode
    }

    fun xessDestroyContext(context: MemorySegment): Int {
        destroyCount++
        return destroyCode
    }

    fun xessD3D12BuildPipelines(context: MemorySegment, library: MemorySegment, blocking: Boolean, flags: Int): Int {
        builds++
        this.blocking = blocking
        builtFlags = flags
        return 0
    }

    fun xessD3D12Init(context: MemorySegment, params: MemorySegment): Int {
        initCount++
        libraryState.copyFrom(params.reinterpret(libraryState.byteSize()))
        return initCode
    }

    fun xessD3D12GetInitParams(context: MemorySegment, params: MemorySegment): Int {
        params.reinterpret(libraryState.byteSize()).copyFrom(libraryState)
        return 0
    }

    fun xessD3D12Execute(context: MemorySegment, command: MemorySegment, params: MemorySegment): Int {
        executeCount++
        frameAddress = params.address()
        d3dFrame.copyFrom(params.reinterpret(d3dFrame.byteSize()))
        return executeCode
    }

    fun xessVKGetRequiredInstanceExtensions(count: MemorySegment, names: MemorySegment, version: MemorySegment): Int {
        count.reinterpret(4).set(JAVA_INT, 0, 2)
        names.storeAddress(extensions)
        version.reinterpret(4).set(JAVA_INT, 0, 4206592)
        return 0
    }

    fun xessVKGetRequiredDeviceExtensions(
        instance: MemorySegment, physical: MemorySegment, count: MemorySegment, names: MemorySegment,
    ): Int {
        count.reinterpret(4).set(JAVA_INT, 0, 1)
        names.storeAddress(extensions)
        return 0
    }

    fun xessVKGetRequiredDeviceFeatures(instance: MemorySegment, physical: MemorySegment, chain: MemorySegment): Int {
        val cell = chain.reinterpret(8)
        head = cell.get(ADDRESS, 0).address()
        cell.set(ADDRESS, 0, context)
        return 0
    }

    fun xessVKCreateContext(
        instance: MemorySegment, physical: MemorySegment, device: MemorySegment, output: MemorySegment,
    ): Int = xessD3D12CreateContext(device, output)

    fun xessVKBuildPipelines(context: MemorySegment, cache: MemorySegment, blocking: Boolean, flags: Int): Int =
        xessD3D12BuildPipelines(context, cache, blocking, flags)

    fun xessVKInit(context: MemorySegment, params: MemorySegment): Int {
        initCount++
        vkState.copyFrom(params.reinterpret(vkState.byteSize()))
        return initCode
    }

    fun xessVKGetInitParams(context: MemorySegment, params: MemorySegment): Int {
        params.reinterpret(vkState.byteSize()).copyFrom(vkState)
        return 0
    }

    fun xessVKExecute(context: MemorySegment, command: MemorySegment, params: MemorySegment): Int {
        executeCount++
        frameAddress = params.address()
        vkFrame.copyFrom(params.reinterpret(vkFrame.byteSize()))
        return executeCode
    }

    override fun close() = arena.close()
}
