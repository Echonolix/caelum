#include "abi_includes.hpp"
#include "probe_resource.hpp"
#include <thread>

// CPU-only implementation of the *original* SDK signatures. It never sends these
// sentinel handles to a driver. Exercise a native worker upcalling into the JVM.
#define PROBE extern "C" __declspec(dllexport)
static Resource device, queue, command, image, factory;
static int proxy, generator;
static constexpr uint64_t fgVersion = 0x80000000000000a1ull;
static constexpr uint64_t chainVersion = 0x80000000000000b2ull;
static constexpr uint64_t firstId = 0x100000009ull;
static constexpr uint64_t initialPresents = 0x8000000000000007ull;
static struct {
    bool vk, chain, fg, ui, prepared, drained, destroyed;
    uint32_t mode, released, resize, hdr;
    uint64_t presents;
    ffxConfigureDescFrameGeneration config;
} s;

static void released() {
    if (!s.chain && !s.fg && s.drained && s.destroyed && !s.ui) ++s.released;
    else s.released = 99;
}

static struct Output final : IUnknown {
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID, void** out) override { *out = this; return S_OK; }
    ULONG STDMETHODCALLTYPE AddRef() override { return 1; }
    ULONG STDMETHODCALLTYPE Release() override { released(); return 0; }
} swap;

PROBE void* witnessObject(int which) {
    command.owner = queue.owner = image.owner = &device;
    image.desc.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    image.desc.Width = 1280;
    image.desc.Height = 720;
    image.desc.DepthOrArraySize = image.desc.MipLevels = 1;
    image.desc.Format = DXGI_FORMAT_R16G16B16A16_FLOAT;
    image.desc.Flags = D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS;
    switch (which) {
    case 0: return &device;
    case 1: return &queue;
    case 2: return &command;
    case 3: return &image;
    default: return &factory;
    }
}
PROBE int witnessState(int key) {
    switch (key) {
    case 0: return s.released;
    case 1: return s.resize;
    case 2: return s.hdr;
    default: return 0;
    }
}
PROBE void witnessMode(int mode) { s.mode = mode; }
static VkDevice dev() { return reinterpret_cast<VkDevice>(0x101); }
static VkSwapchainKHR chain() { return reinterpret_cast<VkSwapchainKHR>(&proxy); }

static VkResult create(VkDevice d, const VkSwapchainCreateInfoKHR* info, const VkAllocationCallbacks* alloc,
                       VkSwapchainKHR* target, void* context) {
    if (d != dev() || !info || info->sType != VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR ||
        alloc || *target != chain() || context != chain() || !s.drained || s.fg) return VK_ERROR_DEVICE_LOST;
    ++s.resize;
    *target = chain();
    return VK_SUCCESS;
}

static void destroy(VkDevice d, VkSwapchainKHR sc, const VkAllocationCallbacks* alloc, void* context) {
    if (d == dev() && sc == chain() && !alloc && context == chain()) released();
}

static VkResult images(VkDevice d, VkSwapchainKHR sc, uint32_t* count, VkImage* output) {
    if (d != dev() || sc != chain() || !count) return VK_ERROR_DEVICE_LOST;
    if (output) {
        if (*count != 2) return VK_INCOMPLETE;
        output[0] = reinterpret_cast<VkImage>(0x111);
        output[1] = reinterpret_cast<VkImage>(0x222);
    }
    *count = 2;
    return VK_SUCCESS;
}

static VkResult acquire(VkDevice d, VkSwapchainKHR sc, uint64_t timeout, VkSemaphore sem, VkFence fence, uint32_t* index) {
    if (d != dev() || sc != chain() || timeout != UINT64_MAX || reinterpret_cast<uintptr_t>(sem) != 0x303 ||
        fence || !index) return VK_ERROR_DEVICE_LOST;
    *index = 1;
    return VK_SUBOPTIMAL_KHR;
}

static void hdr(VkDevice d, uint32_t count, const VkSwapchainKHR* sc, const VkHdrMetadataEXT* data) {
    if (d == dev() && count == 1 && *sc == chain() && data->maxLuminance == 741.0f) ++s.hdr;
}

static uint64_t presentCount(VkSwapchainKHR sc) { return sc == chain() ? s.presents : 0; }

PROBE int witnessPresent() {
    if (!s.chain) return -1;
    const auto& c = s.config;
    if (!c.frameGenerationEnabled) { ++s.presents; return 0; }
    if (!s.fg || !s.prepared || !s.ui || !c.frameGenerationCallback || !c.frameGenerationCallbackUserContext) return -2;
    ffxDispatchDescFrameGeneration data{};
    data.header.type = FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION;
    data.frameID = c.frameID;
    data.numGeneratedFrames = 1;
    data.commandList = &command;
    data.outputs[0].resource = &image;
    uint32_t status = 0;
    std::thread worker([&] {
        status = c.frameGenerationCallback(&data, c.frameGenerationCallbackUserContext);
        if (status == 0 && c.presentCallback) {
            ffxCallbackDescFrameGenerationPresent desc{};
            desc.header.type = FFX_API_CALLBACK_DESC_TYPE_FRAMEGENERATION_PRESENT;
            desc.frameID = c.frameID;
            desc.isGeneratedFrame = true;
            status = c.presentCallback(&desc, c.presentCallbackUserContext);
        }
    });
    worker.join();
    if (!status) s.presents += 2;
    return static_cast<int>(status);
}

static VkResult present(VkQueue q, const VkPresentInfoKHR* info) {
    if (reinterpret_cast<uintptr_t>(q) != 0x200 || info->swapchainCount != 1 || *info->pSwapchains != chain())
        return VK_ERROR_DEVICE_LOST;
    return witnessPresent() == 0 ? VK_SUCCESS : VK_ERROR_DEVICE_LOST;
}

ffxReturnCode_t ffxCreateContext(ffxContext* cell, ffxCreateContextDescHeader* h, const ffxAllocationCallbacks* mem) {
    if (!cell || *cell || !h || !h->pNext || mem) return 6;
    bool generation = h->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION;
    const auto* version = h->pNext;
    const auto* extension = version->pNext;
    if (generation) {
        const auto* desc = reinterpret_cast<const ffxCreateContextDescFrameGeneration*>(h);
        if (!s.chain || s.fg || desc->displaySize.width != 1280 || desc->maxRenderSize.height != 450 ||
            version->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION_VERSION ||
            reinterpret_cast<const ffxCreateContextDescFrameGenerationVersion*>(version)->version != FFX_FRAMEGENERATION_VERSION ||
            !extension || extension->type != (s.vk ? FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK :
                                                        FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_DX12)) return 6;
        if (s.vk) {
            const auto& context = reinterpret_cast<const ffxCreateBackendVKDesc*>(extension)->deviceContext;
            if (context.vkDevice != dev() || !context.vkPhysicalDevice || !context.vkDeviceProcAddr) return 6;
        }
        extension = extension->pNext;
    } else if (h->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK) {
        auto* desc = reinterpret_cast<ffxCreateContextDescFrameGenerationSwapChainVK*>(h);
        if (s.chain || desc->device != dev() || !desc->swapchain || *desc->swapchain != desc->createInfo.oldSwapchain ||
            desc->createInfo.sType != VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR || desc->createInfo.imageExtent.width != 1280 ||
            version->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_VERSION_VK ||
            reinterpret_cast<const ffxCreateContextDescFrameGenerationSwapChainVersionVK*>(version)->version != FFX_FRAMEGENERATION_SWAPCHAIN_VK_VERSION ||
            !extension || extension->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_MODE_VK ||
            !reinterpret_cast<const ffxCreateContextDescFrameGenerationSwapChainModeVK*>(extension)->composeOnPresentQueue) return 6;
        const VkQueueInfoFFXAPI* queues[] = {&desc->gameQueue, &desc->asyncComputeQueue, &desc->presentQueue, &desc->imageAcquireQueue};
        for (int i = 0; i < 4; ++i) {
            if (reinterpret_cast<uintptr_t>(queues[i]->queue) != 0x200 + i || queues[i]->familyIndex != 10 + i ||
                queues[i]->submitFunc != nullptr) return 6;
        }
        extension = extension->pNext;
        *desc->swapchain = chain();
    } else if (h->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_FOR_HWND_DX12) {
        auto* desc = reinterpret_cast<ffxCreateContextDescFrameGenerationSwapChainForHwndDX12*>(h);
        if (s.chain || static_cast<void*>(desc->dxgiFactory) != &factory || static_cast<void*>(desc->gameQueue) != &queue ||
            !desc->hwnd || !desc->desc || desc->fullscreenDesc || !desc->swapchain ||
            version->type != FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_VERSION_DX12 ||
            reinterpret_cast<const ffxCreateContextDescFrameGenerationSwapChainVersionDX12*>(version)->version != FFX_FRAMEGENERATION_SWAPCHAIN_DX12_VERSION)
            return 6;
        *desc->swapchain = reinterpret_cast<IDXGISwapChain4*>(&swap);
    } else return 2;
    if (!extension || extension->type != FFX_API_DESC_TYPE_OVERRIDE_VERSION || extension->pNext ||
        reinterpret_cast<const ffxOverrideVersion*>(extension)->versionId != (generation ? fgVersion : chainVersion)) return 6;
    if (generation) {
        s.fg = true;
        *cell = &generator;
    } else {
        const auto mode = s.mode;
        s = {};
        s.mode = mode;
        s.vk = h->type == FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK;
        s.chain = true;
        s.drained = true;
        s.presents = initialPresents;
        *cell = &proxy;
    }
    return 0;
}

ffxReturnCode_t ffxQuery(ffxContext* cell, ffxQueryDescHeader* h) {
    if (!h) return 6;
    if (h->type == FFX_API_QUERY_DESC_TYPE_GET_VERSIONS && !cell) {
        auto* q = reinterpret_cast<ffxQueryDescGetVersions*>(h);
        const bool fg = q->createDescType == FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION;
        if (!q->device || !q->outputCount || (!fg && q->createDescType != FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK &&
            q->createDescType != FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_FOR_HWND_DX12)) return 6;
        *q->outputCount = 1;
        if (q->versionIds && q->versionNames) {
            q->versionIds[0] = fg ? fgVersion : chainVersion;
            q->versionNames[0] = fg ? "FG" : "swapchain";
        }
        return 0;
    }
    if (!cell || !*cell) return 6;
    if (h->type == FFX_API_QUERY_DESC_TYPE_GET_PROVIDER_VERSION) {
        auto* q = reinterpret_cast<ffxQueryGetProviderVersion*>(h);
        q->versionId = *cell == &generator ? fgVersion : chainVersion;
        q->versionName = *cell == &generator ? "FG" : "swapchain";
        return 0;
    }
    if (h->type == FFX_API_QUERY_DESC_TYPE_FGSWAPCHAIN_FUNCTIONS_VK && *cell == &proxy && s.vk) {
        auto* q = reinterpret_cast<ffxQueryDescSwapchainReplacementFunctionsVK*>(h);
        q->pOutCreateSwapchainFFXAPI = create;
        q->pOutDestroySwapchainFFXAPI = destroy;
        q->pOutGetSwapchainImagesKHR = images;
        q->pOutAcquireNextImageKHR = acquire;
        q->pOutQueuePresentKHR = present;
        q->pOutSetHdrMetadataEXT = hdr;
        q->pOutGetLastPresentCountFFXAPI = s.mode == 1 ? nullptr : presentCount;
        return 0;
    }
    return 2;
}

ffxReturnCode_t ffxConfigure(ffxContext* cell, const ffxConfigureDescHeader* h) {
    if (!cell || !*cell || !h) return 6;
    if (*cell == &generator && h->type == FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATION) {
        auto* c = reinterpret_cast<const ffxConfigureDescFrameGeneration*>(h);
        if (c->swapChain != (s.vk ? static_cast<void*>(chain()) : static_cast<void*>(&swap))) return 6;
        if (c->frameGenerationEnabled && (c->frameID < firstId || c->generationRect.width != 1280 ||
            c->generationRect.height != 720 || c->allowAsyncWorkloads)) return 6;
        s.config = *c;
        s.prepared = false;
        return 0;
    }
    if (*cell != &proxy) return 6;
    if (h->type == FFX_API_CONFIGURE_DESC_TYPE_FGSWAPCHAIN_REGISTERUIRESOURCE_VK && s.vk) {
        auto* c = reinterpret_cast<const ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceVK*>(h);
        s.ui = c->uiResource.resource != nullptr;
        return c->flags == (s.ui ? 3u : 0u) ? 0 : 6;
    }
    if (h->type == FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_REGISTERUIRESOURCE_DX12 && !s.vk) {
        auto* c = reinterpret_cast<const ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceDX12*>(h);
        s.ui = c->uiResource.resource != nullptr;
        return c->flags == (s.ui ? 3u : 0u) ? 0 : 6;
    }
    return 2;
}

ffxReturnCode_t ffxDispatch(ffxContext* cell, const ffxDispatchDescHeader* h) {
    if (!cell || !*cell || !h) return 6;
    if (*cell == &proxy && h->type == (s.vk ? FFX_API_DISPATCH_DESC_TYPE_FGSWAPCHAIN_WAIT_FOR_PRESENTS_VK :
                                                FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATIONSWAPCHAIN_WAIT_FOR_PRESENTS_DX12)) {
        s.drained = true;
        return 0;
    }
    if (*cell != &generator) return 6;
    if (h->type == FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION_PREPARE_V2) {
        auto* d = reinterpret_cast<const ffxDispatchDescFrameGenerationPrepareV2*>(h);
        if (d->frameID != s.config.frameID || !d->commandList || d->renderSize.width != 800 || !d->depth.resource ||
            !d->motionVectors.resource || d->jitterOffset.y != -0.125f || d->motionVectorScale.x != 800.0f ||
            d->cameraForward[2] != 1.0f || d->cameraPosition[1] != -3.0f || d->cameraRight[0] != 1.0f ||
            d->cameraUp[1] != 1.0f || !d->reset || d->frameTimeDelta != 11.25f || d->cameraNear != 0.5f) return 6;
        s.prepared = true;
        s.drained = false;
        return 0;
    }
    if (h->type == FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION) {
        auto* d = reinterpret_cast<const ffxDispatchDescFrameGeneration*>(h);
        return s.prepared && d->frameID == s.config.frameID && d->outputs[0].resource == &image && s.mode != 2 ? 0 : 6;
    }
    return 2;
}

ffxReturnCode_t ffxDestroyContext(ffxContext* cell, const ffxAllocationCallbacks* mem) {
    if (!cell || !*cell || mem || !s.drained || s.ui || s.config.frameGenerationEnabled) return 6;
    if (*cell == &generator && s.fg) s.fg = false;
    else if (*cell == &proxy && s.chain && !s.fg) {
        s.chain = false;
        s.destroyed = true;
    } else return 6;
    *cell = nullptr;
    return 0;
}
