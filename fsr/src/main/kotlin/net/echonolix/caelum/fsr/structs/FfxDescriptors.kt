package net.echonolix.caelum.fsr.structs

import net.echonolix.caelum.AllocateScope
import net.echonolix.caelum.NPointer
import net.echonolix.caelum.NStruct
import net.echonolix.caelum.NValue
import net.echonolix.caelum.calloc
import net.echonolix.caelum.fsr.*

/** Allocate an FFX descriptor in [scope]. The result and its nested views borrow that scope. */
public fun <T : NStruct.Impl<T>> T.allocate(
    scope: AllocateScope,
    block: NPointer<T>.() -> Unit = {},
): NValue<T> {
    val result = scope.calloc(this)
    val tag = descriptorTag(this)
    if (tag != null) NPointer<FfxApiHeader>(result._address).type = tag
    when (this) {
        FfxCreateContextDescUpscaleVersion -> NPointer<FfxCreateContextDescUpscaleVersion>(result._address).version = FFX_UPSCALER_VERSION
        FfxCreateContextDescDenoiser -> NPointer<FfxCreateContextDescDenoiser>(result._address).version = FFX_DENOISER_VERSION
        FfxCreateContextDescFrameGenerationVersion ->
            NPointer<FfxCreateContextDescFrameGenerationVersion>(result._address).version = FFX_FRAMEGENERATION_VERSION
        FfxCreateContextDescFrameGenerationSwapChainVersionDX12 ->
            NPointer<FfxCreateContextDescFrameGenerationSwapChainVersionDX12>(result._address).version = FFX_FRAMEGENERATION_SWAPCHAIN_DX12_VERSION
        FfxCreateContextDescFrameGenerationSwapChainVersionVK ->
            NPointer<FfxCreateContextDescFrameGenerationSwapChainVersionVK>(result._address).version = FFX_FRAMEGENERATION_SWAPCHAIN_VK_VERSION
        FfxDispatchDescUpscale -> NPointer<FfxDispatchDescUpscale>(result._address).apply {
            motionVectorScale.x = 1f
            motionVectorScale.y = 1f
            preExposure = 1f
            viewSpaceToMetersFactor = 1f
        }
    }
    result.ptr().block()
    return result
}

internal fun descriptorTag(type: NStruct): ULong? = when (type) {
    FfxConfigureDescGlobalDebug -> FFX_API_CONFIGURE_DESC_TYPE_GLOBALDEBUG
    FfxConfigureDescGlobalDebug1 -> FFX_API_CONFIGURE_DESC_TYPE_GLOBALDEBUG1
    FfxQueryDescGetVersions -> FFX_API_QUERY_DESC_TYPE_GET_VERSIONS
    FfxOverrideVersion -> FFX_API_DESC_TYPE_OVERRIDE_VERSION
    FfxQueryGetProviderVersion -> FFX_API_QUERY_DESC_TYPE_GET_PROVIDER_VERSION
    FfxCreateBackendDX12Desc -> FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12
    FfxCreateBackendDX12AllocationCallbacksDesc -> FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12_ALLOCATION_CALLBACKS
    FfxCreateBackendVKDesc -> FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK
    FfxCreateBackendVKDesc_DEPRECATED -> FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK_DEPRECATED
    FfxCreateBackendVKAllocationCallbacksDesc -> FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK_ALLOCATION_CALLBACKS
    FfxCreateContextDescUpscale -> FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE
    FfxDispatchDescUpscale -> FFX_API_DISPATCH_DESC_TYPE_UPSCALE
    FfxQueryDescUpscaleGetUpscaleRatioFromQualityMode -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GETUPSCALERATIOFROMQUALITYMODE
    FfxQueryDescUpscaleGetRenderResolutionFromQualityMode -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GETRENDERRESOLUTIONFROMQUALITYMODE
    FfxQueryDescUpscaleGetJitterPhaseCount -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GETJITTERPHASECOUNT
    FfxQueryDescUpscaleGetJitterOffset -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GETJITTEROFFSET
    FfxDispatchDescUpscaleGenerateReactiveMask -> FFX_API_DISPATCH_DESC_TYPE_UPSCALE_GENERATEREACTIVEMASK
    FfxConfigureDescUpscaleKeyValue -> FFX_API_CONFIGURE_DESC_TYPE_UPSCALE_KEYVALUE
    FfxQueryDescUpscaleGetGPUMemoryUsage -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GPU_MEMORY_USAGE
    FfxQueryDescUpscaleGetGPUMemoryUsageV2 -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GPU_MEMORY_USAGE_V2
    FfxQueryDescUpscaleGetResourceRequirements -> FFX_API_QUERY_DESC_TYPE_UPSCALE_GET_RESOURCE_REQUIREMENTS
    FfxCreateContextDescUpscaleVersion -> FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE_VERSION
    FfxCreateContextDescDenoiser -> FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER
    FfxConfigureDescDenoiserKeyValue -> FFX_API_CONFIGURE_DESC_TYPE_DENOISER_KEYVALUE
    FfxDispatchDescDenoiser -> FFX_API_DISPATCH_DESC_TYPE_DENOISER
    FfxDispatchDescDenoiserDebugView -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_DEBUG_VIEW
    FfxDispatchDescDenoiserAmbientOcclusion -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_AMBIENT_OCCLUSION
    FfxDispatchDescDenoiserDirectDiffuse -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_DIRECT_DIFFUSE
    FfxDispatchDescDenoiserDirectSpecular -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_DIRECT_SPECULAR
    FfxDispatchDescDenoiserDominantLight -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_DOMINANT_LIGHT
    FfxDispatchDescDenoiserIndirectDiffuse -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_INDIRECT_DIFFUSE
    FfxDispatchDescDenoiserIndirectSpecular -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_INDIRECT_SPECULAR
    FfxDispatchDescDenoiserSpecularOcclusion -> FFX_API_DISPATCH_DESC_TYPE_DENOISER_SPECULAR_OCCLUSION
    FfxQueryDescDenoiserGetDefaultKeyValue -> FFX_API_QUERY_DESC_TYPE_DENOISER_GET_DEFAULT_KEYVALUE
    FfxQueryDescDenoiserGetGPUMemoryUsage -> FFX_API_QUERY_DESC_TYPE_DENOISER_GPU_MEMORY_USAGE
    FfxApiFloatCoords3D, FfxApiFloat4, FfxApiMatrix4x4, FfxApiFloatBounds, FfxApiDenoiserSignal -> null
    FfxApiHeader, FfxAllocationCallbacks, FfxApiDimensions2D, FfxApiFloatCoords2D, FfxApiResourceDescription,
    FfxApiResource, FfxApiEffectMemoryUsage, FfxApiConstantBufferAllocation, VkDeviceContext -> null
    else -> frameGenerationTag(type)
}

// FfxApiResourceDescription has three anonymous uint32_t unions. Both member
// names must always address the same single word, including from array elements.
public var NPointer<FfxApiResourceDescription>.size: UInt
    get() = width
    set(value) { width = value }

public var NPointer<FfxApiResourceDescription>.stride: UInt
    get() = height
    set(value) { height = value }

public var NPointer<FfxApiResourceDescription>.alignment: UInt
    get() = depth
    set(value) { depth = value }

public var NValue<FfxApiResourceDescription>.size: UInt
    get() = width
    set(value) { width = value }

public var NValue<FfxApiResourceDescription>.stride: UInt
    get() = height
    set(value) { height = value }

public var NValue<FfxApiResourceDescription>.alignment: UInt
    get() = depth
    set(value) { depth = value }
