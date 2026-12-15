package net.echonolix.caelum.vulkan

import net.echonolix.caelum.*
import net.echonolix.caelum.vulkan.enums.VkResult
import net.echonolix.caelum.vulkan.functions.*
import net.echonolix.caelum.vulkan.handles.VkInstance
import net.echonolix.caelum.vulkan.handles.VkHandle
import net.echonolix.caelum.vulkan.handles.VkInstanceHandle
import net.echonolix.caelum.vulkan.handles.VkInstanceFuncContainer
import net.echonolix.caelum.vulkan.handles.value
import java.lang.foreign.MemorySegment
import net.echonolix.caelum.vulkan.structs.VkAllocationCallbacks
import net.echonolix.caelum.vulkan.structs.VkExtensionProperties
import net.echonolix.caelum.vulkan.structs.VkInstanceCreateInfo
import net.echonolix.caelum.vulkan.structs.VkLayerProperties
import java.lang.invoke.MethodHandle

private fun systemGipa(): MethodHandle {
    System.loadLibrary("vulkan-1")
    return APIHelper.downcallHandleOf(APIHelper.findSymbol("vkGetInstanceProcAddr"), _vkGetInstanceProcAddr_fd)!!
}

/** Default Windows loader. A custom [VkLoader] has no effect on this object. */
object Vk : VkLoader(systemGipa(), null, APIHelper::findSymbol)

/**
 * A Vulkan dispatch tree rooted at one loader. All addresses are borrowed. Keep
 * the library loaded until the last device and instance created here are destroyed.
 */
open class VkLoader internal constructor(
    val vkGetInstanceProcAddr: MethodHandle,
    private val deviceProcAddr: MethodHandle?,
    symbol: (String) -> MemorySegment,
) {
    companion object {
        /** Pass a device override only for loaders that expose an explicit device trampoline. */
        @UnsafeAPI
        fun fromProcAddress(instance: MemorySegment, device: MemorySegment? = null): VkLoader {
            require(instance.isNative && instance.address() != 0L)
            require(device == null || device.isNative && device.address() != 0L)
            val gipa = APIHelper.downcallHandleOf(instance, _vkGetInstanceProcAddr_fd)!!
            val gdpa = device?.let { APIHelper.downcallHandleOf(it, _vkGetDeviceProcAddr_fd)!! }
            return VkLoader(gipa, gdpa) { name ->
                val address = MemoryStack {
                    gipa.invokeExact(0L, name.c_str()._address) as Long
                }
                check(address != 0L) { "Loader did not provide $name" }
                MemorySegment.ofAddress(address)
            }
        }
    }

    private class Instance(value: Long, loader: VkLoader) : VkHandle.Stored<VkInstanceHandle>(value), VkInstance {
        override val funcContainer = VkInstanceFuncContainer(value, loader.vkGetInstanceProcAddr, loader.deviceProcAddr)
    }

    val vkCreateInstance: MethodHandle =
        APIHelper.downcallHandleOf(
            symbol("vkCreateInstance"),
            _vkCreateInstance_fd
        )!!
    val vkEnumerateInstanceExtensionProperties: MethodHandle =
        APIHelper.downcallHandleOf(
            symbol("vkEnumerateInstanceExtensionProperties"),
            _vkEnumerateInstanceExtensionProperties_fd
        )!!
    val vkEnumerateInstanceLayerProperties: MethodHandle =
        APIHelper.downcallHandleOf(
            symbol("vkEnumerateInstanceLayerProperties"),
            _vkEnumerateInstanceLayerProperties_fd
        )!!
    val vkEnumerateInstanceVersion: MethodHandle =
        APIHelper.downcallHandleOf(
            symbol("vkEnumerateInstanceVersion"),
            _vkEnumerateInstanceVersion_fd
        )!!

    fun createInstance(
        @CTypeName("VkInstanceCreateInfo*") pCreateInfo: NPointer<VkInstanceCreateInfo>,
        @CTypeName("VkAllocationCallbacks*") pAllocator: NPointer<VkAllocationCallbacks>?
    ): Result<VkInstance> {
        return MemoryStack {
            val instanceV = VkInstance.malloc()
            val result = VkResult.fromNativeData(vkCreateInstance.invokeExact(
                NPointer.toNativeData(pCreateInfo),
                NPointer.toNativeData(pAllocator),
                NPointer.toNativeData(instanceV.ptr())
            ) as Int)
            when (result) {
                VkResult.VK_SUCCESS -> Result.success(Instance(instanceV.value, this@VkLoader))
                VkResult.VK_ERROR_OUT_OF_HOST_MEMORY,
                VkResult.VK_ERROR_OUT_OF_DEVICE_MEMORY,
                VkResult.VK_ERROR_INITIALIZATION_FAILED,
                VkResult.VK_ERROR_LAYER_NOT_PRESENT,
                VkResult.VK_ERROR_EXTENSION_NOT_PRESENT,
                VkResult.VK_ERROR_INCOMPATIBLE_DRIVER -> Result.failure(VkException(result))
                else -> error("Unexpected result from vkCreateInstance: $result")
            }
        }
    }

    fun enumerateInstanceExtensionProperties(
        @CTypeName("char*") pLayerName: NPointer<NChar>?,
        @CTypeName("uint32_t*") pPropertyCount: NPointer<NUInt32>,
        @CTypeName("VkExtensionProperties*") pProperties: NPointer<VkExtensionProperties>?,
    ): Result<Unit> {
        val result = VkResult.fromNativeData(vkEnumerateInstanceExtensionProperties.invokeExact(
            NPointer.toNativeData(pLayerName),
            NPointer.toNativeData(pPropertyCount),
            NPointer.toNativeData(pProperties)
        ) as Int)
        return when (result) {
            VkResult.VK_SUCCESS,
            VkResult.VK_INCOMPLETE -> Result.success(Unit)
            VkResult.VK_ERROR_OUT_OF_HOST_MEMORY,
            VkResult.VK_ERROR_OUT_OF_DEVICE_MEMORY,
            VkResult.VK_ERROR_LAYER_NOT_PRESENT -> Result.failure(VkException(result))
            else -> error("Unexpected result from vkEnumerateInstanceExtensionProperties: $result")
        }
    }

    fun enumerateInstanceLayerProperties(
        @CTypeName("uint32_t*") pPropertyCount: NPointer<NUInt32>,
        @CTypeName("VkLayerProperties*") pProperties: NPointer<VkLayerProperties>?
    ): Result<Unit> {
        val result = VkResult.fromNativeData(vkEnumerateInstanceLayerProperties.invokeExact(
            NPointer.toNativeData(pPropertyCount),
            NPointer.toNativeData(pProperties)
        ) as Int)
        return when (result) {
            VkResult.VK_SUCCESS,
            VkResult.VK_INCOMPLETE -> Result.success(Unit)
            VkResult.VK_ERROR_OUT_OF_HOST_MEMORY,
            VkResult.VK_ERROR_OUT_OF_DEVICE_MEMORY -> Result.failure(VkException(result))
            else -> error("Unexpected result from vkEnumerateInstanceLayerProperties: $result")
        }
    }

    fun enumerateInstanceVersion(
        @CTypeName("uint32_t*") pApiVersion: NPointer<NUInt32>
    ): Result<VkResult> {
        val result = VkResult.fromNativeData(vkEnumerateInstanceVersion.invokeExact(
            NPointer.toNativeData(pApiVersion)
        ) as Int)
        return when (result) {
            VkResult.VK_SUCCESS -> Result.success(result)
            VkResult.VK_ERROR_OUT_OF_HOST_MEMORY -> Result.failure(VkException(result))
            else -> error("Unexpected result from vkEnumerateInstanceVersion: $result")
        }
    }
}
