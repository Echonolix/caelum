#include <windows.h>
#include <d3d12.h>
#include <ffx_antilag2_dx12.h>
#include <vulkan/vulkan_core.h>
#include <cstddef>
#include <cstdio>
#include <type_traits>

// Independent SDK-side signature and object layout checks. No Caelum headers.
namespace al = AMD::AntiLag2DX12;
using C = al::Context;
static_assert(sizeof(C) == 16 && alignof(C) == 8 && offsetof(C, m_pAntiLagAPI) == 0);
static_assert(offsetof(C, m_enabled) == 8 && offsetof(C, m_maxFPS) == 12);
static_assert(std::is_same_v<decltype(&al::Initialize), HRESULT (*)(C*, ID3D12Device*)>);
static_assert(std::is_same_v<decltype(&al::DeInitialize), ULONG (*)(C*)>);
static_assert(std::is_same_v<decltype(&al::Update), HRESULT (*)(C*, bool, unsigned int)>);
static_assert(std::is_same_v<decltype(&al::MarkEndOfFrameRendering), HRESULT (*)(C*)>);
static_assert(std::is_same_v<decltype(&al::SetFrameGenFrameType), HRESULT (*)(C*, bool)>);
static_assert(std::is_same_v<PFN_vkAntiLagUpdateAMD, void (VKAPI_PTR *)(VkDevice, const VkAntiLagDataAMD*)>);

#define RECORD(T, tag) std::printf("record %s %zu %zu %d\n", #T, sizeof(T), alignof(T), tag)
#define FIELD(T, f) std::printf("field %s %s %zu %zu\n", #T, #f, offsetof(T,f), sizeof(T::f))
#define HEADER(T, tag) RECORD(T, tag); FIELD(T, sType); FIELD(T, pNext)

int main() {
    HEADER(VkPhysicalDeviceAntiLagFeaturesAMD, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ANTI_LAG_FEATURES_AMD);
    FIELD(VkPhysicalDeviceAntiLagFeaturesAMD, antiLag);
    HEADER(VkAntiLagDataAMD, VK_STRUCTURE_TYPE_ANTI_LAG_DATA_AMD);
    FIELD(VkAntiLagDataAMD, mode);
    FIELD(VkAntiLagDataAMD, maxFPS);
    FIELD(VkAntiLagDataAMD, pPresentationInfo);
    HEADER(VkAntiLagPresentationInfoAMD, VK_STRUCTURE_TYPE_ANTI_LAG_PRESENTATION_INFO_AMD);
    FIELD(VkAntiLagPresentationInfoAMD, stage);
    FIELD(VkAntiLagPresentationInfoAMD, frameIndex);
    std::printf("modes %d %d %d %d %d\n", VK_ANTI_LAG_MODE_DRIVER_CONTROL_AMD,
                VK_ANTI_LAG_MODE_ON_AMD, VK_ANTI_LAG_MODE_OFF_AMD,
                VK_ANTI_LAG_STAGE_INPUT_AMD, VK_ANTI_LAG_STAGE_PRESENT_AMD);
    C context{};
    if (al::Initialize(&context, nullptr) != E_INVALIDARG ||
        al::Update(&context, true, 0) != E_NOINTERFACE ||
        al::MarkEndOfFrameRendering(&context) != E_NOINTERFACE ||
        al::DeInitialize(&context) != 0) return 1;
    return 0;
}
