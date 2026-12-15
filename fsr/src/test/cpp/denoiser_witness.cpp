#include "abi_includes.hpp"
#include "probe_resource.hpp"

// A D3D12-shaped CPU witness. All signatures and descriptors are the original AMD SDK definitions.
#define PROBE extern "C" __declspec(dllexport)
static constexpr uint64_t version = 0x8000000000000037ull;
static Resource objects[11];
static unsigned mode, destroyed, frames;
static bool active;

PROBE void witnessMode(unsigned value) { mode = value; }
PROBE unsigned witnessCount(unsigned which) { return which == 0 ? destroyed : frames; }
PROBE void* witnessObject(unsigned index) {
    if (index >= 11) return nullptr;
    auto& obj = objects[index];
    obj.owner = &objects[index == 10 ? 1 : 0];
    obj.desc.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    obj.desc.Width = 640;
    obj.desc.Height = 360;
    obj.desc.DepthOrArraySize = obj.desc.MipLevels = 1;
    obj.desc.Format = index == 4 ? DXGI_FORMAT_R32_FLOAT : DXGI_FORMAT_R16G16B16A16_FLOAT;
    obj.desc.Flags = index == 3 ? D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS : D3D12_RESOURCE_FLAG_NONE;
    return &obj;
}

static bool correctVersion(const ffxApiHeader* h) {
    return h && h->type == FFX_API_DESC_TYPE_OVERRIDE_VERSION && !h->pNext &&
           reinterpret_cast<const ffxOverrideVersion*>(h)->versionId == version;
}

ffxReturnCode_t ffxCreateContext(ffxContext* cell, ffxCreateContextDescHeader* h, const ffxAllocationCallbacks* mem) {
    if (active || !cell || *cell || mem || !h || h->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER ||
        !h->pNext || h->pNext->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12 ||
        !correctVersion(h->pNext->pNext)) return 6;
    const auto* backend = reinterpret_cast<const ffxCreateBackendDX12Desc*>(h->pNext);
    const auto* desc = reinterpret_cast<const ffxCreateContextDescDenoiser*>(h);
    if (static_cast<void*>(backend->device) != &objects[0] || desc->version != FFX_DENOISER_VERSION ||
        desc->maxRenderSize.width != 640 || desc->maxRenderSize.height != 360 ||
        desc->signalFlags != FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR || desc->checkerboardSignalFlags != 0 ||
        desc->flags != FFX_DENOISER_ENABLE_VALIDATION) return 6;
    if (mode == 2) return 5;
    active = true;
    *cell = &objects[0];
    return 0;
}

ffxReturnCode_t ffxQuery(ffxContext* cell, ffxQueryDescHeader* h) {
    if (!h || (cell && (!active || *cell != &objects[0]))) return 6;
    if (!cell && h->type == FFX_API_QUERY_DESC_TYPE_GET_VERSIONS) {
        auto* q = reinterpret_cast<ffxQueryDescGetVersions*>(h);
        if (q->createDescType != FFX_API_CREATE_CONTEXT_DESC_TYPE_DENOISER || q->device != &objects[0] ||
            !q->outputCount) return 6;
        *q->outputCount = mode == 1 ? 0 : 1;
        if (q->versionIds && q->versionNames) {
            q->versionIds[0] = version;
            q->versionNames[0] = "indirect specular";
        }
        return 0;
    }
    if (cell && h->type == FFX_API_QUERY_DESC_TYPE_GET_PROVIDER_VERSION) {
        auto* q = reinterpret_cast<ffxQueryGetProviderVersion*>(h);
        q->versionId = mode == 3 ? 1 : version;
        q->versionName = "indirect specular";
        return 0;
    }
    if (h->type == FFX_API_QUERY_DESC_TYPE_DENOISER_GPU_MEMORY_USAGE) {
        auto* q = reinterpret_cast<ffxQueryDescDenoiserGetGPUMemoryUsage*>(h);
        if (q->device != &objects[0] || !q->gpuMemoryUsage || q->maxRenderSize.width != 640 ||
            q->signalFlags != FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR || q->checkerboardSignalFlags ||
            q->flags != FFX_DENOISER_ENABLE_VALIDATION || (!cell && !correctVersion(h->pNext))) return 6;
        q->gpuMemoryUsage->totalUsageInBytes = cell ? 0x8000000200000042ull : 0x100000013ull;
        q->gpuMemoryUsage->aliasableUsageInBytes = 112;
        return 0;
    }
    if (cell && h->type == FFX_API_QUERY_DESC_TYPE_DENOISER_GET_DEFAULT_KEYVALUE) {
        auto* q = reinterpret_cast<ffxQueryDescDenoiserGetDefaultKeyValue*>(h);
        if (!q->data || q->count != 1) return 6;
        if (q->key == FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS) {
            *static_cast<FfxApiFloatBounds*>(q->data) = {0.25f, 240.0f};
        } else if (q->key == FFX_API_CONFIGURE_DENOISER_KEY_STABILITY_BIAS) {
            *static_cast<float*>(q->data) = 0.125f;
        } else return 6;
        return 0;
    }
    return 2;
}

ffxReturnCode_t ffxConfigure(ffxContext* cell, const ffxConfigureDescHeader* h) {
    if (!cell || !active || *cell != &objects[0] || !h || h->type != FFX_API_CONFIGURE_DESC_TYPE_DENOISER_KEYVALUE)
        return 6;
    const auto* q = reinterpret_cast<const ffxConfigureDescDenoiserKeyValue*>(h);
    if (!q->data || q->count != 1) return 6;
    if (q->key == FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS) {
        const auto* bounds = static_cast<const FfxApiFloatBounds*>(q->data);
        return bounds->min == 0.5f && bounds->max == 72.f ? 0 : 6;
    }
    return q->key == FFX_API_CONFIGURE_DENOISER_KEY_STABILITY_BIAS && *static_cast<const float*>(q->data) == 0.75f ? 0 : 6;
}

ffxReturnCode_t ffxDispatch(ffxContext* cell, const ffxDispatchDescHeader* h) {
    if (!cell || !active || *cell != &objects[0] || !h || h->type != FFX_API_DISPATCH_DESC_TYPE_DENOISER ||
        !h->pNext || h->pNext->pNext || h->pNext->type != FFX_API_DISPATCH_DESC_TYPE_DENOISER_INDIRECT_SPECULAR) return 6;
    const auto& d = *reinterpret_cast<const ffxDispatchDescDenoiser*>(h);
    const auto& signal = reinterpret_cast<const ffxDispatchDescDenoiserIndirectSpecular*>(h->pNext)->signal;
    if (d.commandList != &objects[1] || d.renderSize.width != 640 || d.renderSize.height != 360 ||
        d.frameIndex != 0x80000008u + frames || d.flags != (frames == 0 ? 3u : 0u) ||
        d.linearDepth.resource != &objects[4] || d.motionVectors.resource != &objects[5] ||
        d.normals.resource != &objects[6] || d.specularAlbedo.resource != &objects[7] || d.diffuseAlbedo.resource != &objects[8] ||
        signal.input.resource != &objects[2] || signal.output.resource != &objects[3] || signal.checkerboardOrigin != 0 ||
        signal.output.state != FFX_API_RESOURCE_STATE_UNORDERED_ACCESS || signal.input.state != FFX_API_RESOURCE_STATE_COMPUTE_READ ||
        d.cameraPositionDelta.z != -9.0f || d.motionVectorScale.z != 0.8f || d.jitterOffsets.y != -0.25f ||
        d.view.rows[2].y != 9.f || d.projection.rows[1].z != 22.f || d.projection.rows[3].w != 31.f ||
        d.linearDepthBounds.min != 0.1f || d.linearDepthBounds.max != 500.f) return 6;
    if (mode == 4) return 0x89abcdefu;
    ++frames;
    return 0;
}

ffxReturnCode_t ffxDestroyContext(ffxContext* cell, const ffxAllocationCallbacks* mem) {
    if (!active || !cell || *cell != &objects[0] || mem) return 6;
    *cell = nullptr;
    active = false;
    ++destroyed;
    return 0;
}
