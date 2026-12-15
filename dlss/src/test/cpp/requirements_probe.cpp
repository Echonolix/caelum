/* SPDX-License-Identifier: Apache-2.0
 * Opt-in comparison on the same native objects. This creates a Vulkan
 * instance only. No logical device, feature, queue or swapchain is used.
 */
#include "caelum_dlss_ngx.h"
#include <windows.h>
#include <dxgi1_6.h>
#include <wrl/client.h>
#include <vulkan/vulkan.h>
#include <nvsdk_ngx.h>
#include <nvsdk_ngx_vk.h>
#include <cstdio>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void check(bool ok, const char *reason) {
    if (!ok) throw std::runtime_error(reason);
}

void sameResult(const char *operation, NVSDK_NGX_Result direct, uint64_t bridge) {
    std::printf("%s native=0x%08x bridge=0x%016llx\n", operation, static_cast<uint32_t>(direct), bridge);
    check(bridge == static_cast<uint32_t>(direct), "bridge and SDK results differ");
    check(NVSDK_NGX_SUCCEED(direct), "NGX requirements query failed");
}

void sameRequirements(const NVSDK_NGX_FeatureRequirement &native, const CdlRequirements &bridge) {
    check(bridge.supportFlags == static_cast<uint32_t>(native.FeatureSupported), "support flags differ");
    check(bridge.minHardware == native.MinHWArchitecture, "minimum architecture differs");
    check(!std::strncmp(bridge.minOSVersion, native.MinOSVersion, sizeof(native.MinOSVersion)), "minimum OS differs");
    std::printf("support=0x%x minHardware=0x%x minOS=%s\n",
        bridge.supportFlags, bridge.minHardware, bridge.minOSVersion);
    check(!bridge.supportFlags, "Requested NGX feature unsupported on selected adapter");
}

void d3d12(const CdlProject &project, const NVSDK_NGX_FeatureDiscoveryInfo &d) {
    Microsoft::WRL::ComPtr<IDXGIFactory1> factory;
    check(SUCCEEDED(CreateDXGIFactory1(IID_PPV_ARGS(&factory))), "CreateDXGIFactory1 failed");
    for (UINT i = 0;; ++i) {
        Microsoft::WRL::ComPtr<IDXGIAdapter1> adapter;
        const HRESULT hr = factory->EnumAdapters1(i, &adapter);
        if (hr == DXGI_ERROR_NOT_FOUND) break;
        check(SUCCEEDED(hr), "EnumAdapters1 failed");
        DXGI_ADAPTER_DESC1 desc{};
        check(SUCCEEDED(adapter->GetDesc1(&desc)), "GetDesc1 failed");
        if (desc.VendorId != 0x10de || (desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE)) continue;
        std::printf("D3D12 vendor=%04x device=%04x LUID=%08x%08x\n",
            desc.VendorId, desc.DeviceId, static_cast<uint32_t>(desc.AdapterLuid.HighPart),
            static_cast<uint32_t>(desc.AdapterLuid.LowPart));
        NVSDK_NGX_FeatureRequirement direct{};
        CdlRequirements viaBridge{};
        const auto status = NVSDK_NGX_D3D12_GetFeatureRequirements(adapter.Get(), &d, &direct);
        sameResult("D3D12_GetFeatureRequirements", status, cdl_d3d12_requirements(&project, adapter.Get(), &viaBridge));
        sameRequirements(direct, viaBridge);
        return;
    }
    throw std::runtime_error("No NVIDIA DXGI hardware adapter");
}

std::vector<std::string> extensions(const CdlProject &project, const NVSDK_NGX_FeatureDiscoveryInfo &d,
                                    VkInstance instance = nullptr, VkPhysicalDevice physical = nullptr) {
    VkExtensionProperties *native = nullptr;
    uint32_t count = 0;
    const auto status = instance ?
        NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements(instance, physical, &d, &count, &native) :
        NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements(&d, &count, &native);
    check(NVSDK_NGX_SUCCEED(status) && (!count || native), "Missing SDK extension list");
    std::vector<std::string> names;
    for (uint32_t i = 0; i < count; ++i) names.emplace_back(native[i].extensionName);
    std::vector<char> bytes(size_t(count) * VK_MAX_EXTENSION_NAME_SIZE);
    CdlExtensions viaBridge{bytes.data(), count, 0};
    const uint64_t bridge = instance ? cdl_vk_device_extensions(&project, instance, physical, &viaBridge)
                                     : cdl_vk_instance_extensions(&project, &viaBridge);
    sameResult(instance ? "VULKAN_GetFeatureDeviceExtensionRequirements" :
        "VULKAN_GetFeatureInstanceExtensionRequirements", status, bridge);
    check(viaBridge.count == count, "Vulkan extension count differs");
    for (size_t i = 0; i < count; ++i) {
        check(names[i] == bytes.data() + i * VK_MAX_EXTENSION_NAME_SIZE, "Vulkan extension name differs");
        std::printf("extension[%zu]=%s\n", i, names[i].c_str());
    }
    return names;
}

void vulkan(const CdlProject &project, const NVSDK_NGX_FeatureDiscoveryInfo &d) {
    const auto names = extensions(project, d);
    std::vector<const char *> required;
    for (const auto &name : names) required.push_back(name.c_str());
    auto library = LoadLibraryExW(L"vulkan-1.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
    check(library != nullptr, "Missing Windows Vulkan loader");
    const std::unique_ptr<std::remove_pointer_t<HMODULE>, decltype(&FreeLibrary)> loader(library, FreeLibrary);
    auto gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(GetProcAddress(library, "vkGetInstanceProcAddr"));
    check(gipa != nullptr, "Missing vkGetInstanceProcAddr");
    auto create = reinterpret_cast<PFN_vkCreateInstance>(gipa(nullptr, "vkCreateInstance"));
    check(create != nullptr, "Missing vkCreateInstance");
    VkApplicationInfo application{};
    application.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    application.apiVersion = VK_API_VERSION_1_1;
    application.pApplicationName = "Caelum NGX requirements";
    VkInstanceCreateInfo info{};
    info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    info.pApplicationInfo = &application;
    info.enabledExtensionCount = static_cast<uint32_t>(required.size());
    info.ppEnabledExtensionNames = required.data();
    VkInstance instance = nullptr;
    check(create(&info, nullptr, &instance) == VK_SUCCESS, "vkCreateInstance failed");
    auto destroy = reinterpret_cast<PFN_vkDestroyInstance>(gipa(instance, "vkDestroyInstance"));
    check(destroy != nullptr, "Missing vkDestroyInstance");
    const auto cleanup = [destroy](VkInstance handle) { destroy(handle, nullptr); };
    const std::unique_ptr<VkInstance_T, decltype(cleanup)> owned(instance, cleanup);
    auto enumerate = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(gipa(instance, "vkEnumeratePhysicalDevices"));
    auto properties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(gipa(instance, "vkGetPhysicalDeviceProperties2"));
    check(enumerate && properties, "Missing Vulkan 1.1 physical device queries");
    uint32_t count = 0;
    check(enumerate(instance, &count, nullptr) == VK_SUCCESS && count, "No Vulkan adapters");
    std::vector<VkPhysicalDevice> adapters(count);
    check(enumerate(instance, &count, adapters.data()) == VK_SUCCESS, "vkEnumeratePhysicalDevices failed");
    for (uint32_t i = 0; i < count; ++i) {
        VkPhysicalDeviceIDProperties id{};
        id.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES;
        VkPhysicalDeviceProperties2 desc{};
        desc.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        desc.pNext = &id;
        const auto physical = adapters[i];
        properties(physical, &desc);
        if (desc.properties.vendorID != 0x10de) continue;
        std::printf("Vulkan vendor=%04x device=%04x name=%s", desc.properties.vendorID, desc.properties.deviceID, desc.properties.deviceName);
        if (id.deviceLUIDValid) {
            uint64_t luid;
            std::memcpy(&luid, id.deviceLUID, sizeof(luid));
            std::printf(" LUID=%016llx", luid);
        }
        std::puts("");
        NVSDK_NGX_FeatureRequirement direct{};
        CdlRequirements viaBridge{};
        const auto status = NVSDK_NGX_VULKAN_GetFeatureRequirements(instance, physical, &d, &direct);
        sameResult("VULKAN_GetFeatureRequirements", status, cdl_vk_requirements(&project, instance, physical, &viaBridge));
        sameRequirements(direct, viaBridge);
        extensions(project, d, instance, physical);
        return;
    }
    throw std::runtime_error("No NVIDIA Vulkan adapter");
}
}

int wmain(int argc, wchar_t **argv) {
    try {
        check(argc == 4, "Expected writable data directory, NVIDIA feature directory and probe mode");
        const bool denoise = !std::wcscmp(argv[3], L"dlssd-requirements");
        check(denoise || !std::wcscmp(argv[3], L"requirements"), "Unknown NGX feature");
        std::printf("feature=%s\n", denoise ? "RayReconstruction" : "SuperSampling");
        const wchar_t *features = argv[2];
        const CdlProject project{"26c8f002-667e-411d-b1dc-b764ca86a333", "Caelum-1.0",
            reinterpret_cast<const uint16_t *>(argv[1]), reinterpret_cast<const uint16_t *>(features), 0, denoise ? 13u : 1u};
        // Deliberately independent of the bridge's identity helper.
        NVSDK_NGX_FeatureCommonInfo common{};
        common.PathListInfo = {&features, 1};
        NVSDK_NGX_FeatureDiscoveryInfo direct{};
        direct.SDKVersion = NVSDK_NGX_Version_API;
        direct.FeatureID = denoise ? NVSDK_NGX_Feature_RayReconstruction : NVSDK_NGX_Feature_SuperSampling;
        direct.Identifier.IdentifierType = NVSDK_NGX_Application_Identifier_Type_Project_Id;
        direct.Identifier.v.ProjectDesc = {project.projectId, NVSDK_NGX_ENGINE_TYPE_CUSTOM, project.engineVersion};
        direct.ApplicationDataPath = argv[1];
        direct.FeatureInfo = &common;
        d3d12(project, direct);
        vulkan(project, direct);
        return 0;
    } catch (const std::exception &e) {
        std::fprintf(stderr, "NGX requirements: %s\n", e.what());
        return 1;
    }
}
