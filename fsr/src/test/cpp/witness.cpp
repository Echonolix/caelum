#include "abi_includes.hpp"
#include "probe_resource.hpp"

// Two instances of this disposable, CPU-only library export the real signatures.
// No AMD DLL, driver or GPU receives these objects.
#define PROBE extern "C" __declspec(dllexport)
static Resource device, foreign, image, wrong;
static uint64_t version = 0;
static ffxCreateContextDescUpscale* saved = nullptr;
static const ffxAllocationCallbacks* allocator = nullptr;
static void* allocation = nullptr;
static unsigned destroys = 0;
static constexpr uint64_t chosen = 0x80000000abcd1234ull;
static constexpr uint64_t automatic = 0x1020304050607080ull;

PROBE void* witnessObject(int which) {
    auto& obj = which == 1 ? image : wrong;
    obj.owner = which == 1 ? &device : &foreign;
    obj.desc.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    obj.desc.Width = 1600;
    obj.desc.Height = 900;
    obj.desc.DepthOrArraySize = 1;
    obj.desc.MipLevels = 1;
    obj.desc.Format = DXGI_FORMAT_R16G16B16A16_FLOAT;
    obj.desc.Flags = D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS;
    return which == 0 ? &device : &obj;
}
PROBE int witnessDestroys() { return destroys; }

static uint64_t selected(const ffxApiHeader* head, bool needsBackend, bool create) {
    uint64_t id = automatic;
    bool backend = false, apiVersion = false;
    int length = 0;
    for (auto n = head->pNext; n != nullptr; n = n->pNext) {
        if (++length > 3) return 0;
        if (n->type == FFX_API_DESC_TYPE_OVERRIDE_VERSION) {
            id = reinterpret_cast<ffxOverrideVersion*>(n)->versionId;
            if (id != chosen && id != automatic) return 0;
        } else if (n->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12) {
            backend = static_cast<void*>(reinterpret_cast<ffxCreateBackendDX12Desc*>(n)->device) == &device;
        } else if (n->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE_VERSION) {
            apiVersion = reinterpret_cast<ffxCreateContextDescUpscaleVersion*>(n)->version == FFX_UPSCALER_VERSION;
        } else return 0;
    }
    return backend == needsBackend && apiVersion == create ? id : 0;
}

ffxReturnCode_t ffxCreateContext(ffxContext* context, ffxCreateContextDescHeader* desc, const ffxAllocationCallbacks* memory) {
    if (!desc) return SENTINEL;
    if (!context || *context || desc->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE) return 6;
    version = selected(desc, true, true);
    if (!version) return 2;
    auto request = reinterpret_cast<ffxCreateContextDescUpscale*>(desc);
    if (request->maxRenderSize.width != 800 || request->maxUpscaleSize.height != 900) return 6;
    if (request->flags & 0x40000000u) { *context = &wrong; return SENTINEL; }
    if (request->flags & 0x20000000u) return 0;
    saved = request;
    allocator = memory;
    if (memory) {
        allocation = memory->alloc(memory->pUserData, 4096);
        if (!allocation) return 5;
    }
    if (request->fpMessage) request->fpMessage(1, L"FSR \u8a0a\u606f");
    *context = &image;
    return 0;
}

ffxReturnCode_t ffxDestroyContext(ffxContext* context, const ffxAllocationCallbacks* memory) {
    if (!context) return SENTINEL;
    if (*context != &image || memory != allocator || !saved || selected(&saved->header, true, true) != version) return 6;
    if (memory) memory->dealloc(memory->pUserData, allocation);
    saved = nullptr;
    ++destroys;
    *context = nullptr;
    return 0;
}

ffxReturnCode_t ffxQuery(ffxContext* context, ffxQueryDescHeader* desc) {
    if (!desc) return SENTINEL;
    if (context && (*context != &image || desc->pNext)) return 6;
    bool embedded = desc->type == FFX_API_QUERY_DESC_TYPE_GET_VERSIONS ||
        desc->type == FFX_API_QUERY_DESC_TYPE_UPSCALE_GPU_MEMORY_USAGE_V2;
    auto id = context ? version : selected(desc, !embedded, false);
    if (!id) return 4;
    switch (desc->type) {
    case FFX_API_QUERY_DESC_TYPE_GET_VERSIONS: {
        auto& q = *reinterpret_cast<ffxQueryDescGetVersions*>(desc);
        if (context || q.device != &device || q.createDescType != FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE) return 6;
        if (!*q.outputCount && !q.versionIds && !q.versionNames) { *q.outputCount = 2; return 0; }
        if (*q.outputCount != 2 || !q.versionIds || !q.versionNames) return 6;
        q.versionIds[0] = automatic;
        q.versionNames[0] = "automatic";
        q.versionIds[1] = chosen;
        q.versionNames[1] = "explicit";
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_GET_PROVIDER_VERSION: {
        if (!context || (saved->flags & 0x10000000u)) return 7;
        auto& q = *reinterpret_cast<ffxQueryGetProviderVersion*>(desc);
        q.versionId = id;
        q.versionName = id == automatic ? "automatic" : "explicit";
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GETRENDERRESOLUTIONFROMQUALITYMODE: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetRenderResolutionFromQualityMode*>(desc);
        if (q.qualityMode != FFX_UPSCALE_QUALITY_MODE_QUALITY) return 6;
        *q.pOutRenderWidth = q.displayWidth / 2;
        *q.pOutRenderHeight = q.displayHeight / 2;
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GETUPSCALERATIOFROMQUALITYMODE: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetUpscaleRatioFromQualityMode*>(desc);
        *q.pOutUpscaleRatio = id == automatic ? 1.5f : 2.f;
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GETJITTERPHASECOUNT: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetJitterPhaseCount*>(desc);
        *q.pOutPhaseCount = int(q.displayWidth / q.renderWidth) * 8;
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GETJITTEROFFSET: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetJitterOffset*>(desc);
        if (*q.pOutX != 0.f || *q.pOutY != 0.f) return 6;
        *q.pOutX = float(q.index) / q.phaseCount;
        *q.pOutY = -0.375f;
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GPU_MEMORY_USAGE_V2: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetGPUMemoryUsageV2*>(desc);
        if (context || q.device != &device || q.maxRenderSize.width != 800 || q.maxUpscaleSize.height != 900) return 6;
        *q.gpuMemoryUsageUpscaler = {id, 0xabcd};
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GPU_MEMORY_USAGE: {
        if (!context) return 6;
        *reinterpret_cast<ffxQueryDescUpscaleGetGPUMemoryUsage*>(desc)->gpuMemoryUsageUpscaler = {id, 0xabcd};
        break;
    }
    case FFX_API_QUERY_DESC_TYPE_UPSCALE_GET_RESOURCE_REQUIREMENTS: {
        auto& q = *reinterpret_cast<ffxQueryDescUpscaleGetResourceRequirements*>(desc);
        q.required_resources = 7;
        q.optional_resources = 0x8000000000000038ull;
        break;
    }
    default: return 2;
    }
    return 0;
}

ffxReturnCode_t ffxConfigure(ffxContext* context, const ffxConfigureDescHeader* desc) {
    if (!desc) return SENTINEL;
    if (!context || *context != &image || desc->type != FFX_API_CONFIGURE_DESC_TYPE_UPSCALE_KEYVALUE) return 6;
    auto& q = *reinterpret_cast<const ffxConfigureDescUpscaleKeyValue*>(desc);
    return q.key == 1 && q.ptr && *static_cast<float*>(q.ptr) == 0.625f ? 0 : 6;
}

ffxReturnCode_t ffxDispatch(ffxContext* context, const ffxDispatchDescHeader* desc) {
    if (!desc) return SENTINEL;
    if (!context || *context != &image || desc->pNext) return 6;
    if (desc->type == FFX_API_DISPATCH_DESC_TYPE_UPSCALE_GENERATEREACTIVEMASK) {
        auto& q = *reinterpret_cast<const ffxDispatchDescUpscaleGenerateReactiveMask*>(desc);
        return q.commandList == &image && q.colorOpaqueOnly.resource == &image && q.colorPreUpscale.resource == &image &&
            q.outReactive.state == 2 && q.outReactive.resource == &image && q.renderSize.width == 800 &&
            q.scale == 0.5f && q.cutoffThreshold == 0.25f && q.binaryValue == 1.f && q.flags == 5 ? 0 : 6;
    }
    if (desc->type != FFX_API_DISPATCH_DESC_TYPE_UPSCALE) return 2;
    auto& q = *reinterpret_cast<const ffxDispatchDescUpscale*>(desc);
    if (q.flags == 0xaaaaaaaau) return SENTINEL;
    return q.commandList == &image && q.color.resource == &image && q.depth.state == 4 && q.motionVectors.state == 4 &&
        q.output.resource == &image && q.output.state == 2 && q.output.description.format == FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT &&
        q.color.description.width == 1600 && q.color.description.depth == 1 && q.color.description.mipCount == 1 &&
        q.renderSize.height == 450 && q.upscaleSize.width == 1600 && q.frameTimeDelta == 17.5f && q.preExposure == 1.f &&
        q.motionVectorScale.x == 1.f && q.motionVectorScale.y == 1.f && q.jitterOffset.x == 0.25f && q.jitterOffset.y == -0.375f &&
        q.cameraNear == 0.125f && q.cameraFar == 4096.f && q.cameraFovAngleVertical == 1.375f &&
        q.enableSharpening && q.sharpness == 0.75f && q.reset == (q.reactive.resource != nullptr) &&
        q.reset == (q.exposure.resource != nullptr) && q.reset == (q.transparencyAndComposition.resource != nullptr) ? 0 : 6;
}

PROBE void writeArray(ffxDispatchDescUpscale* records) {
    auto& r = records[1];
    r.header.type = 0xfedcba9876543210ull;
    r.color.description.size = 0x80214365;
    r.output.description.stride = 0xafb12345;
    r.output.description.alignment = 0xc1f08279;
    r.output.state = 0x87213456;
    r.jitterOffset.y = -0.375f;
    r.enableSharpening = true;
    r.reset = false;
    r.cameraFar = 741.5f;
    r.flags = 0x80706051;
}

PROBE int readArray(const ffxDispatchDescUpscale* records) {
    auto& r = records[1];
    return records[0].flags == 0xafff1234 && r.header.type == 0x89876543210fedcbull &&
        r.color.description.width == 0xad019753 && r.output.description.height == 0xfab12345 &&
        r.output.description.depth == 0xec960279 && r.output.state == 0xb9634751 &&
        r.motionVectorScale.y == -2.25f && !r.enableSharpening && r.reset &&
        r.viewSpaceToMetersFactor == 0.75f && r.flags == 0x8a306052;
}
