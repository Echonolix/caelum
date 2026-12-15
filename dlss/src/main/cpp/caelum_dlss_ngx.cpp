/* SPDX-License-Identifier: Apache-2.0 */
#define CDL_BUILD
#include "ngx_conversions.hpp"
#include <cstdio>
#include <cstring>
#include <memory>
#include <set>

namespace {
thread_local char diagnostic[1024];
// Windows JVMs can preload an older MSVCP140 than the build toolchain.
// A native SRW lock avoids the CRT's version-sensitive std::mutex layout.
SRWLOCK sdkMutex = SRWLOCK_INIT;
struct SdkLock {
    SdkLock() { AcquireSRWLockExclusive(&sdkMutex); }
    ~SdkLock() { ReleaseSRWLockExclusive(&sdkMutex); }
    SdkLock(const SdkLock &) = delete;
    SdkLock &operator=(const SdkLock &) = delete;
};
using DeviceKey = std::pair<bool, uintptr_t>;
std::set<DeviceKey> activeDevices;

uint64_t error(CdlError code, const char *message, uint32_t ngx = 0) noexcept {
    std::snprintf(diagnostic, sizeof(diagnostic), "%s", message);
    return (uint64_t(code) << 32) | ngx;
}

uint64_t result(NVSDK_NGX_Result r) {
    if (NVSDK_NGX_FAILED(r)) {
        const wchar_t *text = GetNGXResultAsString(r);
        if (!text || !WideCharToMultiByte(CP_UTF8, 0, text, -1, diagnostic, sizeof(diagnostic), nullptr, nullptr))
            std::snprintf(diagnostic, sizeof(diagnostic), "NGX error 0x%08x", static_cast<uint32_t>(r));
    }
    return static_cast<uint32_t>(r);
}

template<class Call>
uint64_t guarded(Call call) noexcept {
    diagnostic[0] = 0;
    try {
        // The NGX headers make serializing access the caller's responsibility.
        SdkLock lock;
        return call();
    } catch (const std::exception &e) {
        return error(CDL_EXCEPTION, e.what());
    } catch (...) {
        return error(CDL_EXCEPTION, "unhandled C++ exception in NGX");
    }
}

bool valid(const CdlProject *p) {
    return p && p->dataPath && *p->dataPath && p->featurePath && *p->featurePath &&
        (p->featureId == NVSDK_NGX_Feature_SuperSampling || p->featureId == NVSDK_NGX_Feature_RayReconstruction) &&
        (p->applicationId || (p->projectId && *p->projectId && p->engineVersion && *p->engineVersion));
}

uint64_t requirements(const CdlProject *p, void *instance, void *adapter, CdlRequirements *out) {
    if (!out) return error(CDL_BAD_ARGUMENT, "missing requirements output");
    *out = {};
    if (!valid(p) || !adapter) return error(CDL_BAD_ARGUMENT, "invalid identity or adapter");
    cdl::Identity id(*p);
    NVSDK_NGX_FeatureRequirement req{};
    const auto r = instance ? NVSDK_NGX_VULKAN_GetFeatureRequirements(static_cast<VkInstance>(instance),
        static_cast<VkPhysicalDevice>(adapter), &id.discovery, &req) :
        NVSDK_NGX_D3D12_GetFeatureRequirements(static_cast<IDXGIAdapter *>(adapter), &id.discovery, &req);
    if (NVSDK_NGX_SUCCEED(r)) {
        out->supportFlags = static_cast<uint32_t>(req.FeatureSupported);
        out->minHardware = req.MinHWArchitecture;
        static_assert(sizeof(req.MinOSVersion) < sizeof(out->minOSVersion));
        std::memcpy(out->minOSVersion, req.MinOSVersion, sizeof(req.MinOSVersion));
    }
    return result(r);
}

uint64_t extensions(const CdlProject *p, void *instance, void *physical, CdlExtensions *out) {
    if (!out) return error(CDL_BAD_ARGUMENT, "missing extension output");
    out->count = 0;
    if (!valid(p)) return error(CDL_BAD_ARGUMENT, "invalid identity");
    cdl::Identity id(*p);
    VkExtensionProperties *names = nullptr;
    uint32_t count = 0;
    const auto r = instance ? NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements(
        static_cast<VkInstance>(instance), static_cast<VkPhysicalDevice>(physical), &id.discovery, &count, &names)
        : NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements(&id.discovery, &count, &names);
    if (NVSDK_NGX_FAILED(r)) return result(r);
    if (count && !names) return error(CDL_BAD_OUTPUT, "missing Vulkan extension names", r);
    out->count = count;
    if (!out->names) return result(r);
    if (count > out->capacity) return error(CDL_CAPACITY, "Vulkan extension count changed", r);
    for (size_t i = 0; i < count; ++i) {
        if (!std::memchr(names[i].extensionName, 0, VK_MAX_EXTENSION_NAME_SIZE))
            return error(CDL_BAD_OUTPUT, "unterminated Vulkan extension name", r);
        std::memcpy(out->names + i * CDL_EXTENSION_NAME_SIZE, names[i].extensionName, CDL_EXTENSION_NAME_SIZE);
    }
    return result(r);
}
}

struct CdlSession {
    cdl::Identity id;
    void *device;
    bool vk;
    bool registered = false;
    uint32_t tables = 0;

    CdlSession(const CdlProject &p, void *d, bool vulkan) : id(p), device(d), vk(vulkan) {}
    bool denoise() const { return id.discovery.FeatureID == NVSDK_NGX_Feature_RayReconstruction; }
    DeviceKey key() const { return {vk, reinterpret_cast<uintptr_t>(device)}; }
    ~CdlSession() { if (registered) activeDevices.erase(key()); }
};

struct CdlParameters {
    CdlSession *owner;
    NVSDK_NGX_Parameter *table = nullptr;
    bool capability;
    bool inUse = false;
    cdl::VulkanImages images;

    CdlParameters(CdlSession *s, bool caps) : owner(s), capability(caps) {}
};

struct CdlFeature {
    CdlParameters *parameters = nullptr;
    NVSDK_NGX_Handle *handle = nullptr;
    bool packedRoughness = false;
};

extern "C" {
uint32_t cdl_abi_version() { return CDL_ABI_VERSION; }
uint32_t cdl_sdk_version() { return CDL_SDK_VERSION; }
uint32_t cdl_ngx_version() { return NVSDK_NGX_Version_API; }
const char *cdl_last_error() { return diagnostic; }

uint64_t cdl_vk_instance_extensions(const CdlProject *p, CdlExtensions *out) {
    return guarded([&] { return extensions(p, nullptr, nullptr, out); });
}

uint64_t cdl_vk_device_extensions(const CdlProject *p, void *instance, void *physical, CdlExtensions *out) {
    return guarded([&] {
        if (!instance || !physical) return error(CDL_BAD_ARGUMENT, "missing Vulkan instance or physical device");
        return extensions(p, instance, physical, out);
    });
}

uint64_t cdl_d3d12_requirements(const CdlProject *p, void *adapter, CdlRequirements *out) {
    return guarded([&] { return requirements(p, nullptr, adapter, out); });
}

uint64_t cdl_vk_requirements(const CdlProject *p, void *instance, void *physical, CdlRequirements *out) {
    return guarded([&] {
        if (!instance) return error(CDL_BAD_ARGUMENT, "missing Vulkan instance");
        return requirements(p, instance, physical, out);
    });
}
}

namespace {
uint64_t initialize(const CdlProject *p, void *device, const CdlVkDevice *vk, CdlSession **out) {
    if (!out) return error(CDL_BAD_ARGUMENT, "missing session output");
    *out = nullptr;
    if (!valid(p) || !device || (vk && (!vk->instance || !vk->physicalDevice ||
            !vk->getInstanceProcAddr || !vk->getDeviceProcAddr)))
        return error(CDL_BAD_ARGUMENT, "invalid identity, device or Vulkan dispatch");

    auto session = std::make_unique<CdlSession>(*p, device, vk != nullptr);
    session->registered = activeDevices.insert(session->key()).second;
    if (!session->registered) return error(CDL_IN_USE, "device already initialized");
    auto &id = session->id;
    const auto data = id.data.c_str();
    NVSDK_NGX_Result r;
    if (vk) {
        const auto instance = static_cast<VkInstance>(vk->instance);
        const auto physical = static_cast<VkPhysicalDevice>(vk->physicalDevice);
        const auto logical = static_cast<VkDevice>(device);
        const auto gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(vk->getInstanceProcAddr);
        const auto gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(vk->getDeviceProcAddr);
        r = p->applicationId ?
            NVSDK_NGX_VULKAN_Init(p->applicationId, data, instance, physical, logical, gipa, gdpa, &id.common) :
            NVSDK_NGX_VULKAN_Init_with_ProjectID(id.id.c_str(), NVSDK_NGX_ENGINE_TYPE_CUSTOM, id.engine.c_str(),
                data, instance, physical, logical, gipa, gdpa, &id.common);
    } else {
        auto *d3d = static_cast<ID3D12Device *>(device);
        r = p->applicationId ?
            NVSDK_NGX_D3D12_Init(p->applicationId, data, d3d, &id.common) :
            NVSDK_NGX_D3D12_Init_with_ProjectID(id.id.c_str(), NVSDK_NGX_ENGINE_TYPE_CUSTOM,
                id.engine.c_str(), data, d3d, &id.common);
    }
    if (NVSDK_NGX_SUCCEED(r)) *out = session.release();
    return result(r);
}

uint64_t parameters(CdlSession *s, CdlParameters **out, bool capability) {
    if (!out) return error(CDL_BAD_ARGUMENT, "missing parameter output");
    *out = nullptr;
    if (!s) return error(CDL_BAD_ARGUMENT, "missing session");
    auto p = std::make_unique<CdlParameters>(s, capability);
    const auto r = capability ?
        (s->vk ? NVSDK_NGX_VULKAN_GetCapabilityParameters(&p->table) : NVSDK_NGX_D3D12_GetCapabilityParameters(&p->table)) :
        (s->vk ? NVSDK_NGX_VULKAN_AllocateParameters(&p->table) : NVSDK_NGX_D3D12_AllocateParameters(&p->table));
    if (NVSDK_NGX_FAILED(r)) return result(r);
    if (!p->table) return error(CDL_BAD_OUTPUT, "NGX returned a null parameter table", r);
    ++s->tables;
    *out = p.release();
    return result(r);
}

bool capabilities(const CdlSession *s, const CdlParameters *p) {
    return s && p && p->owner == s && p->capability;
}

// The typed Kotlin facade checks COM interface classes. Query the parent of
// each borrowed child too, because a valid resource can belong to another GPU.
bool onDevice(void *expected, void *child) {
    ID3D12Device *actual = nullptr;
    if (FAILED(static_cast<ID3D12DeviceChild *>(child)->GetDevice(IID_PPV_ARGS(&actual))) || !actual) return false;
    const bool matches = expected == actual;
    actual->Release();
    return matches;
}

uint64_t create(CdlSession *s, void *command, CdlParameters *p, const CdlCreate *c, CdlFeature **out, bool vk) {
    if (!out) return error(CDL_BAD_ARGUMENT, "missing feature output");
    *out = nullptr;
    if (!s || !command || !p || !c || !cdl::presetKey(c->quality) || !c->renderWidth ||
        !c->renderHeight || !c->outputWidth || !c->outputHeight || c->outputSubrects > 1)
        return error(CDL_BAD_ARGUMENT, "invalid feature creation parameters");
    if (s->vk != vk || p->owner != s || p->capability || (!vk && !onDevice(s->device, command)))
        return error(CDL_WRONG_OWNER, "feature backend, device or parameter table mismatch");
    if (p->inUse) return error(CDL_IN_USE, "parameter table already belongs to a feature");
    auto f = std::make_unique<CdlFeature>();
    if (c->packedRoughness > 1 || c->linearDepth > 1 || (!s->denoise() && (c->packedRoughness || c->linearDepth)))
        return error(CDL_BAD_ARGUMENT, "invalid reconstruction flags");
    p->table->Set(cdl::presetKey(c->quality, s->denoise()), c->preset);
    NVSDK_NGX_Result r;
    if (s->denoise()) {
        auto desc = cdl::denoiseCreation(*c);
        f->packedRoughness = c->packedRoughness != 0;
        r = vk ?
            NGX_VULKAN_CREATE_DLSSD_EXT1(static_cast<VkDevice>(s->device), static_cast<VkCommandBuffer>(command),
                c->creationNodeMask, c->visibilityNodeMask, &f->handle, p->table, &desc) :
            NGX_D3D12_CREATE_DLSSD_EXT(static_cast<ID3D12GraphicsCommandList *>(command),
                c->creationNodeMask, c->visibilityNodeMask, &f->handle, p->table, &desc);
    } else {
        auto desc = cdl::creation(*c);
        r = vk ?
            NGX_VULKAN_CREATE_DLSS_EXT1(static_cast<VkDevice>(s->device), static_cast<VkCommandBuffer>(command),
                c->creationNodeMask, c->visibilityNodeMask, &f->handle, p->table, &desc) :
            NGX_D3D12_CREATE_DLSS_EXT(static_cast<ID3D12GraphicsCommandList *>(command),
                c->creationNodeMask, c->visibilityNodeMask, &f->handle, p->table, &desc);
    }
    if (NVSDK_NGX_FAILED(r)) return result(r);
    if (!f->handle) return error(CDL_BAD_OUTPUT, "NGX returned a null feature", r);
    p->inUse = true;
    f->parameters = p;
    *out = f.release();
    return result(r);
}

bool valid(const CdlFrame *f) {
    return f && f->renderWidth && f->renderHeight && f->reset <= 1 &&
        f->invertIndicatorX <= 1 && f->invertIndicatorY <= 1;
}

bool valid(const CdlVkImage &i) {
    return i.image && i.view && i.format && i.width && i.height && i.aspectMask && i.levelCount && i.layerCount;
}
}

extern "C" {
uint64_t cdl_init_d3d12(const CdlProject *p, void *device, CdlSession **out) {
    return guarded([&] { return initialize(p, device, nullptr, out); });
}

uint64_t cdl_init_vk(const CdlProject *p, const CdlVkDevice *device, CdlSession **out) {
    return guarded([&] { return initialize(p, device ? device->device : nullptr, device, out); });
}

uint64_t cdl_get_capabilities(CdlSession *s, CdlParameters **out) {
    return guarded([&] { return parameters(s, out, true); });
}

uint64_t cdl_allocate(CdlSession *s, CdlParameters **out) {
    return guarded([&] { return parameters(s, out, false); });
}

uint64_t cdl_read_capabilities(CdlSession *s, CdlParameters *p, CdlCapabilities *out) {
    return guarded([&] {
        if (!out) return error(CDL_BAD_ARGUMENT, "missing capabilities output");
        *out = {};
        if (!capabilities(s, p)) return error(CDL_WRONG_OWNER, "invalid capability table");
        auto *table = p->table;
        const bool rr = s->denoise();
        const auto r = table->Get(rr ? NVSDK_NGX_Parameter_SuperSamplingDenoising_Available :
            NVSDK_NGX_Parameter_SuperSampling_Available, &out->available);
        if (NVSDK_NGX_FAILED(r)) return result(r);
        out->needsDriverResult = table->Get(rr ? NVSDK_NGX_Parameter_SuperSamplingDenoising_NeedsUpdatedDriver :
            NVSDK_NGX_Parameter_SuperSampling_NeedsUpdatedDriver, &out->needsDriver);
        out->minDriverMajorResult = table->Get(rr ? NVSDK_NGX_Parameter_SuperSamplingDenoising_MinDriverVersionMajor :
            NVSDK_NGX_Parameter_SuperSampling_MinDriverVersionMajor, &out->minDriverMajor);
        out->minDriverMinorResult = table->Get(rr ? NVSDK_NGX_Parameter_SuperSamplingDenoising_MinDriverVersionMinor :
            NVSDK_NGX_Parameter_SuperSampling_MinDriverVersionMinor, &out->minDriverMinor);
        int init = 0;
        out->featureInitQueryResult = table->Get(rr ? NVSDK_NGX_Parameter_SuperSamplingDenoising_FeatureInitResult :
            NVSDK_NGX_Parameter_SuperSampling_FeatureInitResult, &init);
        out->featureInitResult = static_cast<uint32_t>(init);
        return result(r);
    });
}

uint64_t cdl_optimal(CdlSession *s, CdlParameters *p, CdlSettings *out) {
    return guarded([&] {
        if (!out || !out->outputWidth || !out->outputHeight || !cdl::presetKey(out->quality))
            return error(CDL_BAD_ARGUMENT, "invalid target size or quality");
        if (!capabilities(s, p)) return error(CDL_WRONG_OWNER, "invalid capability table");
        CdlSettings q{};
        q.outputWidth = out->outputWidth;
        q.outputHeight = out->outputHeight;
        q.quality = out->quality;
        const auto optimal = s->denoise() ? NGX_DLSSD_GET_OPTIMAL_SETTINGS : NGX_DLSS_GET_OPTIMAL_SETTINGS;
        const auto r = optimal(p->table, q.outputWidth, q.outputHeight,
            static_cast<NVSDK_NGX_PerfQuality_Value>(q.quality), &q.renderWidth, &q.renderHeight,
            &q.maxWidth, &q.maxHeight, &q.minWidth, &q.minHeight, &q.sharpness);
        *out = q;
        return result(r);
    });
}

uint64_t cdl_stats(CdlSession *s, CdlParameters *p, CdlStats *out) {
    return guarded([&] {
        if (!out) return error(CDL_BAD_ARGUMENT, "missing stats output");
        *out = {};
        if (!capabilities(s, p)) return error(CDL_WRONG_OWNER, "invalid capability table");
        const auto stats = s->denoise() ? NGX_DLSSD_GET_STATS_2 : NGX_DLSS_GET_STATS_2;
        return result(stats(p->table, &out->allocatedBytes, &out->optimizationLevel, &out->devBranch));
    });
}

uint64_t cdl_create_d3d12(CdlSession *s, void *cmd, CdlParameters *p, const CdlCreate *c, CdlFeature **out) {
    return guarded([&] { return create(s, cmd, p, c, out, false); });
}

uint64_t cdl_create_vk(CdlSession *s, void *cmd, CdlParameters *p, const CdlCreate *c, CdlFeature **out) {
    return guarded([&] { return create(s, cmd, p, c, out, true); });
}

uint64_t cdl_evaluate_d3d12(CdlSession *s, void *cmd, CdlFeature *feature, const CdlFrame *frame, const CdlD3D12Images *images) {
    return guarded([&] {
        if (!s || !cmd || !feature || !valid(frame) || !images || !images->color ||
            !images->depth || !images->motion || !images->output)
            return error(CDL_BAD_ARGUMENT, "missing D3D12 image or frame input");
        auto *p = feature->parameters;
        if (s->vk || p->owner != s || s->denoise()) return error(CDL_WRONG_OWNER, "D3D12 feature owner mismatch");
        for (void *child : {cmd, images->color, images->depth, images->motion, images->output,
                 images->exposure, images->bias, images->transparency}) {
            if (child && !onDevice(s->device, child)) return error(CDL_WRONG_OWNER, "D3D12 device mismatch");
        }
        auto eval = cdl::d3d12Frame(*frame, *images);
        return result(NGX_D3D12_EVALUATE_DLSS_EXT(static_cast<ID3D12GraphicsCommandList *>(cmd),
            feature->handle, p->table, &eval));
    });
}

uint64_t cdl_evaluate_vk(CdlSession *s, void *cmd, CdlFeature *feature, const CdlFrame *frame, const CdlVkImages *images) {
    return guarded([&] {
        if (!s || !cmd || !feature || !valid(frame) || !images || !valid(images->color) ||
            !valid(images->depth) || !valid(images->motion) || !valid(images->output) ||
            (images->exposure.image && !valid(images->exposure)) || (images->bias.image && !valid(images->bias)) ||
            (images->transparency.image && !valid(images->transparency)))
            return error(CDL_BAD_ARGUMENT, "missing Vulkan image or frame input");
        auto *p = feature->parameters;
        if (!s->vk || p->owner != s || s->denoise()) return error(CDL_WRONG_OWNER, "Vulkan feature owner mismatch");
        auto eval = p->images.evaluate(*frame, *images);
        return result(NGX_VULKAN_EVALUATE_DLSS_EXT(static_cast<VkCommandBuffer>(cmd), feature->handle, p->table, &eval));
    });
}

uint64_t cdl_evaluate_dlssd_d3d12(CdlSession *s, void *cmd, CdlFeature *feature, const CdlFrame *frame, CdlD3D12Denoise *r) {
    return guarded([&] {
        if (!s || !cmd || !feature || !valid(frame) || !r || !r->images.color || !r->images.depth ||
            !r->images.motion || !r->images.output || !r->diffuseAlbedo || !r->specularAlbedo || !r->normals ||
            feature->packedRoughness != (r->roughness == nullptr))
            return error(CDL_BAD_ARGUMENT, "missing D3D12 reconstruction input or incompatible roughness packing");
        auto *p = feature->parameters;
        if (s->vk || p->owner != s || !s->denoise()) return error(CDL_WRONG_OWNER, "D3D12 DLSSD owner mismatch");
        for (void *child : {cmd, r->images.color, r->images.depth, r->images.motion, r->images.output, r->images.exposure,
                 r->images.bias, r->diffuseAlbedo, r->specularAlbedo, r->normals, r->roughness, r->diffuseHitDistance, r->specularHitDistance}) {
            if (child && !onDevice(s->device, child)) return error(CDL_WRONG_OWNER, "D3D12 reconstruction device mismatch");
        }
        auto eval = cdl::d3d12Denoise(*frame, *r);
        return result(NGX_D3D12_EVALUATE_DLSSD_EXT(static_cast<ID3D12GraphicsCommandList *>(cmd), feature->handle, p->table, &eval));
    });
}

uint64_t cdl_evaluate_dlssd_vk(CdlSession *s, void *cmd, CdlFeature *feature, const CdlFrame *frame, CdlVkDenoise *r) {
    return guarded([&] {
        if (!s || !cmd || !feature || !valid(frame) || !r || !valid(r->images.color) || !valid(r->images.depth) ||
            !valid(r->images.motion) || !valid(r->images.output) || !valid(r->diffuseAlbedo) || !valid(r->specularAlbedo) ||
            !valid(r->normals) || feature->packedRoughness != (r->roughness.image == nullptr))
            return error(CDL_BAD_ARGUMENT, "missing Vulkan reconstruction input or incompatible roughness packing");
        for (const auto *optional : {&r->images.exposure, &r->images.bias, &r->roughness, &r->diffuseHitDistance, &r->specularHitDistance}) {
            if (optional->image && !valid(*optional)) return error(CDL_BAD_ARGUMENT, "invalid optional Vulkan DLSSD resource");
        }
        auto *p = feature->parameters;
        if (!s->vk || p->owner != s || !s->denoise()) return error(CDL_WRONG_OWNER, "Vulkan DLSSD owner mismatch");
        auto eval = p->images.denoise(*frame, *r);
        return result(NGX_VULKAN_EVALUATE_DLSSD_EXT(static_cast<VkCommandBuffer>(cmd), feature->handle, p->table, &eval));
    });
}

uint64_t cdl_release(CdlSession *s, CdlFeature *feature) {
    return guarded([&] {
        if (!s || !feature || feature->parameters->owner != s)
            return error(CDL_WRONG_OWNER, "invalid feature owner");
        std::unique_ptr<CdlFeature> owned(feature);
        owned->parameters->inUse = false;
        return result(s->vk ? NVSDK_NGX_VULKAN_ReleaseFeature(owned->handle) : NVSDK_NGX_D3D12_ReleaseFeature(owned->handle));
    });
}

uint64_t cdl_destroy(CdlSession *s, CdlParameters *p) {
    return guarded([&] {
        if (!s || !p || p->owner != s) return error(CDL_WRONG_OWNER, "invalid parameter owner");
        if (p->inUse) return error(CDL_IN_USE, "parameter table is still in use");
        std::unique_ptr<CdlParameters> owned(p);
        --s->tables;
        return result(s->vk ? NVSDK_NGX_VULKAN_DestroyParameters(owned->table) : NVSDK_NGX_D3D12_DestroyParameters(owned->table));
    });
}

uint64_t cdl_shutdown(CdlSession *s) {
    return guarded([&] {
        if (!s) return error(CDL_BAD_ARGUMENT, "missing session");
        if (s->tables) return error(CDL_IN_USE, "live NGX parameter tables");
        std::unique_ptr<CdlSession> owned(s);
        return result(s->vk ? NVSDK_NGX_VULKAN_Shutdown1(static_cast<VkDevice>(s->device)) :
            NVSDK_NGX_D3D12_Shutdown1(static_cast<ID3D12Device *>(s->device)));
    });
}
}
