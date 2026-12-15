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
import net.echonolix.caelum.glfw.functions.glfwCreateWindowSurface
import net.echonolix.caelum.upscaling.providers.*
import net.echonolix.caelum.fsr.FsrAntiLagVulkan
import java.lang.foreign.*
import java.lang.foreign.ValueLayout.*

private const val VALIDATION = "VK_LAYER_KHRONOS_validation"

internal class VulkanDevice(
    life: Lifetime,
    val options: Options,
    val evidence: Evidence,
) {
    val sl = if (options.latency == Latency.REFLEX) Streamline(life, evidence) else null
    private val loader = if (sl == null) Vk else VkLoader.fromProcAddress(sl.api.vkGetInstanceProcAddr, sl.api.vkGetDeviceProcAddr)
    val window = GlfwSurface(life, options, evidence, sl?.api?.vkGetInstanceProcAddr)
    val intel = if (options.mode == Mode.XESS) loadIntel(life, evidence) else null
    val nvidia = if (options.mode == Mode.DLSS && sl == null) Ngx(life, evidence) else null
    val instance: VkInstance
    val surface: VkSurfaceKHR
    val physical: VkPhysicalDevice
    val device: VkDevice
    val queue: VkQueue
    val queues: List<VkQueue>
    val queueFamily: UInt
    val timestampBits: Int
    val timestampPeriod: Double
    val name: String
    val memoryTypes: List<VkMemoryPropertyFlags>
    val gipa: MemorySegment
    val gdpa: MemorySegment

    init {
        val arena = life.arena
        val validation = if (options.validation) Validation(life, evidence) else null
        val debugInfo = validation?.createInfo()
        val extensions = window.extensions.toMutableSet()
        sl?.requirements?.forEach { extensions += it.vkInstanceExtensions }
        val available = arena.extensions(loader).toMutableSet()
        val layers = mutableListOf<String>()
        val loaderVersion = arena.u32()
        loader.enumerateInstanceVersion(loaderVersion).getOrThrow()
        val intelRequirements = intel?.vulkanInstanceRequirements()
        val apiLevel = maxOf(VK_1_3, intelRequirements?.minApiVersion ?: 0).toUInt()
        if (loaderVersion.value < apiLevel) throw Unsupported("Vulkan API $apiLevel required")
        extensions += intelRequirements?.extensions.orEmpty()
        nvidia?.let { extensions += it.runtime.vulkanInstanceExtensions(it.project) }
        if (validation != null) {
            val count = arena.u32()
            loader.enumerateInstanceLayerProperties(count, null).getOrThrow()
            val properties = arena.array(VkLayerProperties, count.value.toInt())
            loader.enumerateInstanceLayerProperties(count, properties.ptr()).getOrThrow()
            val index = (0 until count.value.toInt()).firstOrNull { properties[it.toLong()].layerName.utf8() == VALIDATION }
                ?: throw Unavailable("Vulkan validation layer not installed")
            val layer = properties[index.toLong()]
            evidence.meta("validationLayerSpecVersion", layer.specVersion)
            evidence.meta("validationLayerImplementationVersion", layer.implementationVersion)
            layers += VALIDATION
            extensions += "VK_EXT_debug_utils"
            // The Streamline interposer checks the loader's global extension
            // list only. Set the layer's synchronization option in the process environment.
            if (sl == null) {
                extensions += "VK_EXT_validation_features"
                available += arena.extensions(loader, layer = VALIDATION)
            } else if (System.getenv("VK_LAYER_VALIDATE_SYNC") != "1" &&
                !System.getenv("VK_LAYER_ENABLES").orEmpty().contains("VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT")) {
                throw Unavailable("Set VK_LAYER_VALIDATE_SYNC=1 for Streamline synchronization validation")
            }
        }
        evidence.meta("validation", if (validation != null) "$VALIDATION + synchronization" else "disabled")
        evidence.meta("loaderVersion", loaderVersion.value)
        evidence.meta("instanceExtensions", extensions)
        requireExtensions(available, extensions)
        val app = arena.struct(VkApplicationInfo) {
            pApplicationName = arena.text("Caelum upscaling")
            pEngineName = arena.text("Caelum")
            apiVersion = apiLevel
        }
        val create = arena.struct(VkInstanceCreateInfo) {
            pApplicationInfo = app.ptr()
            enabledLayerCount = layers.size.toUInt()
            ppEnabledLayerNames = arena.names(layers)
            enabledExtensionCount = extensions.size.toUInt()
            ppEnabledExtensionNames = arena.names(extensions)
            if (debugInfo != null) {
                pNext = if (sl != null) debugInfo.ptr() else arena.struct(VkValidationFeaturesEXT) {
                    pNext = debugInfo.ptr()
                    enabledValidationFeatureCount = 1u
                    pEnabledValidationFeatures = arena.allocateFrom(JAVA_INT,
                        VkValidationFeatureEnableEXT.SYNCHRONIZATION_VALIDATION_EXT.value).pointer()
                }.ptr()
            }
        }
        instance = loader.createInstance(create.ptr(), null).getOrThrow()
        life.defer { instance.destroyInstance(null) }
        if (sl != null) life.defer { sl.shutdown() }
        if (debugInfo != null) {
            val messenger = instance.createDebugUtilsMessengerEXT(debugInfo.ptr(), null).getOrThrow()
            life.defer { instance.destroyDebugUtilsMessengerEXT(messenger, null) }
        }
        surface = glfwCreateWindowSurface(instance, window.window, null).getOrThrow()
        life.defer { instance.destroySurfaceKHR(surface, null) }
        val adapter = choosePhysicalDevice(arena, apiLevel)
        physical = adapter.gpu
        name = adapter.name
        queueFamily = adapter.family
        timestampBits = adapter.timestampBits
        timestampPeriod = adapter.timestampPeriod
        evidence.meta("timestampValidBits", timestampBits)
        evidence.meta("timestampNsPerTick", timestampPeriod)
        evidence.meta("gpu", name)
        evidence.meta("uuid", adapter.uuid)
        evidence.meta("luid", adapter.luid)
        evidence.meta("driver", adapter.driver)
        evidence.meta("deviceApi", adapter.api)
        evidence.meta("queueFamily", queueFamily)
        sl?.probe(physical, false)
        val supported = arena.extensions(loader, physical)
        val required = linkedSetOf("VK_KHR_swapchain")
        // Streamline adds VK_NV_low_latency2 to the device. Its dependency must also be enabled.
        if (sl != null && "VK_NV_low_latency2" in supported) required += "VK_KHR_present_id"
        if (options.ray != RayMode.OFF) {
            required += listOf("VK_KHR_acceleration_structure", "VK_KHR_deferred_host_operations", "VK_KHR_ray_query")
        }
        if (options.latency == Latency.ANTILAG) {
            if (!FsrAntiLagVulkan.supports(physical, supported)) throw Unsupported("VK_AMD_anti_lag not available on $name")
            required += "VK_AMD_anti_lag"
        }
        // The pinned Vulkan FSR 3.1.6 provider declares this SPIR-V extension.
        if (options.mode == Mode.FSR || options.generation == Generation.FSR) required += "VK_KHR_compute_shader_derivatives"
        intel?.let { required += it.vulkanDeviceExtensions(physical) }
        nvidia?.let {
            it.checkSupport(it.runtime.vulkanRequirements(it.project, physical))
            required += it.runtime.vulkanDeviceExtensions(it.project, physical)
        }
        requireExtensions(supported, required)
        evidence.meta("deviceExtensions", required)
        val queueTotal = if (options.generation == Generation.FSR) 4 else 1
        if (adapter.queueCount < queueTotal) throw Unsupported("Need $queueTotal separate graphics queues, found ${adapter.queueCount}")
        val priority = arena.allocate(JAVA_FLOAT, queueTotal.toLong())
        for (i in 0 until queueTotal) priority.setAtIndex(JAVA_FLOAT, i.toLong(), 1f)
        evidence.meta("applicationQueues", queueTotal)
        val q = arena.struct(VkDeviceQueueCreateInfo) {
            queueFamilyIndex = queueFamily
            queueCount = queueTotal.toUInt()
            pQueuePriorities = priority.pointer()
        }
        val chain = features(arena)
        val deviceCreate = arena.struct(VkDeviceCreateInfo) {
            pNext = chain
            queueCreateInfoCount = 1u
            pQueueCreateInfos = q.ptr()
            enabledExtensionCount = required.size.toUInt()
            ppEnabledExtensionNames = arena.names(required)
        }
        device = physical.createDevice(deviceCreate.ptr(), null).getOrThrow()
        life.defer { device.destroyDevice(null) }
        if (sl != null) {
            life.defer { sl.shutdown() }
            evidence.meta("slSetVulkanDevice", sl.api.setVulkanDevice(device).slCheck("Streamline Vulkan device"))
            sl.probe(physical, true)
        }
        gipa = sl?.api?.vkGetInstanceProcAddr ?: APIHelper.findSymbol("vkGetInstanceProcAddr")
        gdpa = sl?.api?.vkGetDeviceProcAddr ?: APIHelper.findSymbol("vkGetDeviceProcAddr")
        val out = arena.allocate(JAVA_LONG)
        queues = List(queueTotal) { index ->
            device.getDeviceQueue(queueFamily, index.toUInt(), out.pointer<VkQueueHandle>())
            VkQueue.fromNativeData(device, out.get(JAVA_LONG, 0))
        }
        queue = queues.first()
        val memory = arena.struct(VkPhysicalDeviceMemoryProperties)
        physical.getPhysicalDeviceMemoryProperties(memory.ptr())
        memoryTypes = List(memory.memoryTypeCount.toInt()) { memory.memoryTypes[it.toLong()].propertyFlags }
    }

    private data class Adapter(
        val gpu: VkPhysicalDevice, val name: String, val discrete: Boolean, val uuid: String, val luid: String?,
        val family: UInt, val driver: String, val api: UInt,
        val timestampBits: Int, val timestampPeriod: Double, val queueCount: Int,
    )

    private fun choosePhysicalDevice(arena: Arena, apiLevel: UInt): Adapter {
        val count = arena.u32()
        instance.enumeratePhysicalDevices(count, null).getOrThrow()
        if (count.value == 0u) throw Unsupported("No Vulkan device")
        val handles = arena.allocate(JAVA_LONG, count.value.toLong())
        instance.enumeratePhysicalDevices(count, handles.pointer<VkPhysicalDeviceHandle>()).getOrThrow()
        val target = options.adapter?.lowercase()?.removePrefix("0x")?.replace("-", "")?.replace(":", "")
        val adapters = mutableListOf<Adapter>()
        for (index in 0 until count.value.toInt()) {
            val gpu = VkPhysicalDevice.fromNativeData(instance, handles.getAtIndex(JAVA_LONG, index.toLong()))
            val id = arena.struct(VkPhysicalDeviceIDProperties)
            val props = arena.struct(VkPhysicalDeviceProperties2) { pNext = id.ptr() }
            gpu.getPhysicalDeviceProperties2(props.ptr())
            val info = props.properties
            if (info.apiVersion < apiLevel || info.deviceType == VkPhysicalDeviceType.CPU) continue
            val uuid = MemorySegment.ofAddress(id.deviceUUID._address).reinterpret(16).toArray(JAVA_BYTE).toHexString()
            val luid = if (id.deviceLUIDValid != 0u) MemorySegment.ofAddress(id.deviceLUID._address)
                .reinterpret(8).get(JAVA_LONG_UNALIGNED, 0).toHexString() else null
            if (target != null && target != uuid && target != luid) continue
            val families = arena.u32()
            gpu.getPhysicalDeviceQueueFamilyProperties(families, null)
            val entries = arena.array(VkQueueFamilyProperties, families.value.toInt())
            gpu.getPhysicalDeviceQueueFamilyProperties(families, entries.ptr())
            val present = arena.u32()
            for (i in 0 until families.value.toInt()) {
                val flags = entries[i.toLong()].queueFlags
                if (VkQueueFlags.GRAPHICS !in flags || VkQueueFlags.COMPUTE !in flags) continue
                gpu.getPhysicalDeviceSurfaceSupportKHR(i.toUInt(), surface, present).getOrThrow()
                if (present.value == 0u) continue
                adapters += Adapter(gpu, info.deviceName.utf8(), info.deviceType == VkPhysicalDeviceType.DISCRETE_GPU,
                    uuid, luid, i.toUInt(), info.driverVersion.toString(), info.apiVersion,
                    entries[i.toLong()].timestampValidBits.toInt(), info.limits.timestampPeriod.toDouble(),
                    entries[i.toLong()].queueCount.toInt())
                break
            }
        }
        return adapters.maxByOrNull { it.discrete } ?: throw Unsupported("No matching Vulkan graphics/compute/present adapter $target")
    }

    private fun features(arena: Arena): NPointer<out VkStruct<*>> {
        val derivatives = if (options.mode == Mode.FSR || options.generation == Generation.FSR) {
            arena.struct(VkPhysicalDeviceComputeShaderDerivativesFeaturesKHR)
        } else null
        val query = if (options.ray != RayMode.OFF) arena.struct(VkPhysicalDeviceRayQueryFeaturesKHR) else null
        val acceleration = query?.let { arena.struct(VkPhysicalDeviceAccelerationStructureFeaturesKHR) { pNext = it.ptr() } }
        val v13 = arena.struct(VkPhysicalDeviceVulkan13Features) {
            if (acceleration != null) pNext = acceleration.ptr()
            if (derivatives != null) pNext = derivatives.ptr()
        }
        val v12 = arena.struct(VkPhysicalDeviceVulkan12Features) { pNext = v13.ptr() }
        val v11 = arena.struct(VkPhysicalDeviceVulkan11Features) { pNext = v12.ptr() }
        val available = arena.struct(VkPhysicalDeviceFeatures2) { pNext = v11.ptr() }
        physical.getPhysicalDeviceFeatures2(available.ptr())
        if (v13.dynamicRendering == 0u) throw Unsupported("Dynamic rendering unavailable")
        evidence.meta("supported", mapOf(
            "dynamicRendering" to v13.dynamicRendering, "shaderFloat16" to v12.shaderFloat16,
            "shaderInt16" to available.features.shaderInt16, "storageBuffer16BitAccess" to v11.storageBuffer16BitAccess,
            "subgroupSizeControl" to v13.subgroupSizeControl, "computeFullSubgroups" to v13.computeFullSubgroups,
            "synchronization2" to v13.synchronization2, "computeDerivativeGroupLinear" to derivatives?.computeDerivativeGroupLinear,
        ))
        val advanced = options.mode == Mode.FSR || options.mode == Mode.DLSS || sl != null || options.generation == Generation.FSR
        val core13 = arena.struct(VkPhysicalDeviceVulkan13Features) {
            dynamicRendering = 1u
            if (sl != null) {
                if (v13.privateData == 0u) throw Unsupported("Streamline requires Vulkan privateData")
                privateData = 1u
            }
            if (derivatives != null) {
                if (derivatives.computeDerivativeGroupLinear == 0u) throw Unsupported("FSR requires linear compute derivatives")
                pNext = arena.struct(VkPhysicalDeviceComputeShaderDerivativesFeaturesKHR) {
                    computeDerivativeGroupLinear = 1u
                }.ptr()
            }
            if (advanced) {
                subgroupSizeControl = v13.subgroupSizeControl
                computeFullSubgroups = v13.computeFullSubgroups
                synchronization2 = v13.synchronization2
                maintenance4 = v13.maintenance4
            }
        }
        val core12 = arena.struct(VkPhysicalDeviceVulkan12Features) {
            pNext = core13.ptr()
            if (options.generation == Generation.FSR && v12.timelineSemaphore == 0u) {
                throw Unsupported("FSR Frame Generation requires timeline semaphores")
            }
            if (advanced) {
                shaderFloat16 = v12.shaderFloat16
                shaderInt8 = v12.shaderInt8
                bufferDeviceAddress = v12.bufferDeviceAddress
                descriptorIndexing = v12.descriptorIndexing
                timelineSemaphore = v12.timelineSemaphore
            }
        }
        val core11 = arena.struct(VkPhysicalDeviceVulkan11Features) {
            pNext = core12.ptr()
            if (advanced) storageBuffer16BitAccess = v11.storageBuffer16BitAccess
        }
        val enabled = arena.struct(VkPhysicalDeviceFeatures2) {
            pNext = core11.ptr()
            if (options.generation == Generation.FSR) {
                // The 3.1.7 UI compositor supplies a static non-unit line width.
                features.wideLines = available.features.wideLines
            }
            if (advanced) {
                features.shaderInt16 = available.features.shaderInt16
                features.shaderInt64 = available.features.shaderInt64
                features.shaderStorageImageExtendedFormats = available.features.shaderStorageImageExtendedFormats
                features.shaderStorageImageWriteWithoutFormat = available.features.shaderStorageImageWriteWithoutFormat
                features.shaderStorageImageReadWithoutFormat = available.features.shaderStorageImageReadWithoutFormat
                features.shaderStorageBufferArrayDynamicIndexing = available.features.shaderStorageBufferArrayDynamicIndexing
                features.shaderSampledImageArrayDynamicIndexing = available.features.shaderSampledImageArrayDynamicIndexing
                features.shaderStorageImageArrayDynamicIndexing = available.features.shaderStorageImageArrayDynamicIndexing
            }
        }
        if (query != null && acceleration != null) {
            if (query.rayQuery == 0u || acceleration.accelerationStructure == 0u ||
                v12.bufferDeviceAddress == 0u || available.features.shaderStorageImageExtendedFormats == 0u) {
                throw Unsupported("Missing rayQuery, accelerationStructure, bufferDeviceAddress or extended storage formats")
            }
            enabled.features.shaderStorageImageExtendedFormats = 1u
            core12.bufferDeviceAddress = 1u
            core13.pNext = arena.struct(VkPhysicalDeviceAccelerationStructureFeaturesKHR) {
                accelerationStructure = 1u
                pNext = arena.struct(VkPhysicalDeviceRayQueryFeaturesKHR) { rayQuery = 1u }.ptr()
            }.ptr()
        }
        if (options.latency == Latency.ANTILAG) {
            enabled.pNext = arena.struct(VkPhysicalDeviceAntiLagFeaturesAMD) {
                antiLag = 1u
                pNext = core11.ptr()
            }.ptr()
        }
        val original = MemorySegment.ofAddress(enabled._address)
        val head = intel?.vulkanDeviceFeatures(physical, original) ?: original
        val seen = linkedSetOf<VkStructureType>()
        var current: NPointer<out VkStruct<*>> = head.pointer<VkStruct.Companion>()
        while (current._address != 0L) {
            check(seen.add(current.sType)) { "Duplicate Vulkan feature ${current.sType}" }
            current = current.pNext
        }
        evidence.meta("featureChain", seen)
        evidence.meta("enabled", mapOf(
            "rayQuery" to query?.rayQuery, "accelerationStructure" to acceleration?.accelerationStructure,
            "bufferDeviceAddress" to core12.bufferDeviceAddress,
            "dynamicRendering" to core13.dynamicRendering, "privateData" to core13.privateData, "shaderFloat16" to core12.shaderFloat16,
            "shaderInt16" to enabled.features.shaderInt16, "storageBuffer16BitAccess" to core11.storageBuffer16BitAccess,
            "subgroupSizeControl" to core13.subgroupSizeControl, "computeFullSubgroups" to core13.computeFullSubgroups,
            "synchronization2" to core13.synchronization2, "computeDerivativeGroupLinear" to derivatives?.computeDerivativeGroupLinear,
        ))
        return head.pointer<VkStruct.Companion>()
    }
}
