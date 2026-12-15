#include "abi_includes.hpp"
#include <initializer_list>

static_assert(sizeof(void*) == 8 && sizeof(wchar_t) == 2 && sizeof(bool) == 1);
static_assert(std::is_same_v<ffxStructType_t, uint64_t>);
static_assert(std::is_same_v<ffxReturnCode_t, uint32_t>);
static_assert(std::is_same_v<ffxContext, void*>);
static_assert(std::is_same_v<decltype(&ffxCreateContext), uint32_t(*)(void**, ffxApiHeader*, const ffxAllocationCallbacks*)>);
static_assert(std::is_same_v<decltype(&ffxDestroyContext), uint32_t(*)(void**, const ffxAllocationCallbacks*)>);
static_assert(std::is_same_v<decltype(&ffxQuery), uint32_t(*)(void**, ffxApiHeader*)>);
static_assert(std::is_same_v<decltype(&ffxConfigure), uint32_t(*)(void**, const ffxApiHeader*)>);
static_assert(std::is_same_v<decltype(&ffxDispatch), uint32_t(*)(void**, const ffxApiHeader*)>);
static_assert(std::is_same_v<PfnFfxCreateContext, decltype(&ffxCreateContext)>);
static_assert(std::is_same_v<PfnFfxDestroyContext, decltype(&ffxDestroyContext)>);
static_assert(std::is_same_v<PfnFfxConfigure, decltype(&ffxConfigure)>);
static_assert(std::is_same_v<PfnFfxQuery, decltype(&ffxQuery)>);
static_assert(std::is_same_v<PfnFfxDispatch, decltype(&ffxDispatch)>);
static_assert(std::is_same_v<ffxApiMessage, void(*)(uint32_t, const wchar_t*)>);
static_assert(std::is_same_v<ffxAlloc, void*(*)(void*, uint64_t)>);
static_assert(std::is_same_v<ffxDealloc, void(*)(void*, void*)>);
static_assert(std::is_same_v<PfnFfxResourceAllocatorFunc, uint32_t(*)(uint32_t, D3D12_RESOURCE_STATES,
    const D3D12_HEAP_PROPERTIES*, const D3D12_RESOURCE_DESC*, const FfxApiResourceDescription*,
    const D3D12_CLEAR_VALUE*, ID3D12Resource**)>);
static_assert(std::is_same_v<PfnFfxResourceDeallocatorFunc, uint32_t(*)(uint32_t, ID3D12Resource*)>);
static_assert(std::is_same_v<PfnFfxHeapAllocatorFunc, uint32_t(*)(uint32_t, const D3D12_HEAP_DESC*, bool, ID3D12Heap**, uint64_t*)>);
static_assert(std::is_same_v<PfnFfxHeapDeallocatorFunc, uint32_t(*)(uint32_t, ID3D12Heap*, uint64_t, uint64_t)>);
#ifndef CAELUM_DENOISER
static_assert(std::is_same_v<PfnFfxResourceAllocatorFuncVK, uint32_t(*)(uint32_t)>);
static_assert(std::is_same_v<PfnFfxResourceDeallocatorFuncVK, uint32_t(*)(uint32_t)>);
#endif
static_assert(std::is_same_v<FfxApiConstantBufferAllocator, FfxApiConstantBufferAllocation(*)(void*, uint64_t)>);
#ifndef CAELUM_DENOISER
static_assert(std::is_same_v<decltype(VkDeviceContext::vkDeviceProcAddr), PFN_vkGetDeviceProcAddr>);
#endif
#ifdef CAELUM_FG
static_assert(std::is_same_v<FfxApiPresentCallbackFunc, uint32_t(*)(ffxCallbackDescFrameGenerationPresent*, void*)>);
static_assert(std::is_same_v<FfxApiFrameGenerationDispatchFunc, uint32_t(*)(ffxDispatchDescFrameGeneration*, void*)>);
static_assert(std::is_same_v<FfxWaitCallbackFunc, int32_t(*)(wchar_t*, uint64_t)>);
static_assert(std::is_same_v<PFN_vkQueueSubmitFFXAPI, VkResult(*)(uint32_t, const VkSubmitInfo*, VkFence)>);
static_assert(std::is_same_v<PFN_getLastPresentCountFFXAPI, uint64_t(*)(VkSwapchainKHR)>);
static_assert(std::is_same_v<PFN_vkCreateSwapchainFFXAPI, VkResult(*)(VkDevice, const VkSwapchainCreateInfoKHR*,
    const VkAllocationCallbacks*, VkSwapchainKHR*, void*)>);
static_assert(std::is_same_v<PFN_vkDestroySwapchainFFXAPI, void(*)(VkDevice, VkSwapchainKHR, const VkAllocationCallbacks*, void*)>);
static_assert(std::is_same_v<PFN_vkGetSwapchainImagesKHR, VkResult(*)(VkDevice, VkSwapchainKHR, uint32_t*, VkImage*)>);
static_assert(std::is_same_v<PFN_vkAcquireNextImageKHR, VkResult(*)(VkDevice, VkSwapchainKHR, uint64_t, VkSemaphore, VkFence, uint32_t*)>);
static_assert(std::is_same_v<PFN_vkQueuePresentKHR, VkResult(*)(VkQueue, const VkPresentInfoKHR*)>);
static_assert(std::is_same_v<PFN_vkSetHdrMetadataEXT, void(*)(VkDevice, uint32_t, const VkSwapchainKHR*, const VkHdrMetadataEXT*)>);
#elif defined(CAELUM_DENOISER)
static_assert(std::is_same_v<decltype(ffxDispatchDescDenoiser::frameIndex), uint32_t>);
static_assert(std::is_same_v<decltype(ffxDispatchDescDenoiser::projection), FfxApiMatrix4x4>);
static_assert(std::is_same_v<decltype(FfxApiMatrix4x4::rows), FfxApiFloat4[4]>);
static_assert(std::is_same_v<decltype(ffxConfigureDescDenoiserKeyValue::count), uint64_t>);
#else
static_assert(std::is_same_v<decltype(ffxDispatchDescUpscale::enableSharpening), bool>);
static_assert(std::is_same_v<decltype(ffxDispatchDescUpscale::reset), bool>);
#endif

template<class T> const char* kind() {
    if constexpr (std::is_enum_v<T>) return kind<std::underlying_type_t<T>>();
    if constexpr (std::is_array_v<T>) return kind<std::remove_extent_t<T>>();
    if constexpr (std::is_pointer_v<T>) return "ptr";
    if constexpr (std::is_class_v<T>) return "group";
    if constexpr (std::is_floating_point_v<T>) return "float";
    if constexpr (std::is_same_v<T, bool>) return "bool";
    if constexpr (std::is_unsigned_v<T>) return "uint";
    if constexpr (std::is_signed_v<T>) return "int";
    return "unknown";
}

#define RECORD(T) std::printf("record %s %zu %zu\n", #T, sizeof(T), alignof(T))
#define FIELD(T,F) std::printf("field %s %s %zu %zu %s\n", #T, #F, offsetof(T,F), sizeof(T::F), kind<decltype(T::F)>())
#define ENUM(T,K) std::printf("enum %s %s %zu %d\n", #T, #K, sizeof(T), int(K))
#define CONSTANT(K) std::printf("constant %s %llu\n", #K, static_cast<unsigned long long>(K))

#include "probe_resource.hpp"

void result(const FfxApiResource& resource) {
    const auto& r = resource.description;
    std::printf(" %u %u %u %u %u %u %u %u %u\n", r.type, r.format, r.width, r.height, r.depth,
                r.mipCount, r.usage, r.flags, resource.state);
}

int main() {
#include "records.inc"
#if !defined(CAELUM_DENOISER) && !defined(CAELUM_FG)
    for (int i = 0; i < 256; ++i) {
        auto fmt = VkFormat(i);
        std::printf("format %d %u %u %u %d %d\n", i, ffxApiGetSurfaceFormatDX12(DXGI_FORMAT(i)),
            ffxApiGetSurfaceFormatVK(fmt), ffxApiGetSurfaceFormatToGamma(i), ffxApiIsDepthFormat(fmt), ffxApiIsStencilFormat(fmt));
    }
    for (int dimension = 0; dimension <= 4; ++dimension) {
        for (int format : {10, 20, 40, 45, 55, 61}) {
            Resource mock;
            auto& d = mock.desc;
            d.Dimension = D3D12_RESOURCE_DIMENSION(dimension);
            d.Format = DXGI_FORMAT(format);
            d.Width = 0x100004321ull;
            d.Height = 73;
            d.DepthOrArraySize = format == 10 ? 6 : 3;
            d.MipLevels = 5;
            d.Flags = D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS;
            std::printf("dx %d %d %u", dimension, format, d.DepthOrArraySize);
            auto resource = ffxApiGetResourceDX12(&mock, 0x81u, 16u);
            if (resource.resource != &mock) return 1;
            result(resource);
        }
    }
    VkImage image = reinterpret_cast<VkImage>(0x10001);
    for (int type = 0; type <= 2; ++type) {
        for (int format : {37, 44, 97, 125, 127, 129, 130}) {
            for (uint32_t extra : {0u, 16u}) {
                VkImageCreateInfo info{};
                info.imageType = VkImageType(type);
                info.format = VkFormat(format);
                info.extent = {135, 77, 3};
                info.arrayLayers = 6;
                info.mipLevels = 4;
                info.usage = VK_IMAGE_USAGE_STORAGE_BIT;
                info.flags = VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT | VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT;
                std::printf("vk %d %d %u", type, format, extra);
                auto resource = ffxApiGetResourceVK(image, ffxApiGetImageResourceDescriptionVK(image, info, extra), 0x82u);
                if (resource.resource != image) return 2;
                result(resource);
            }
        }
    }
    VkBufferCreateInfo buffer{};
    buffer.size = 0x10000ab12ull;
    buffer.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
    auto nativeBuffer = reinterpret_cast<VkBuffer>(0x20001);
    std::printf("buffer");
    result(ffxApiGetResourceVK(nativeBuffer, ffxApiGetBufferResourceDescriptionVK(nativeBuffer, buffer, 16u), 0x83u));
#endif
}
