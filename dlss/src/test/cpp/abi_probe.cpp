/* SPDX-License-Identifier: Apache-2.0 */
#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <vulkan/vulkan.h>
#include <nvsdk_ngx_helpers.h>
#include <nvsdk_ngx_helpers_vk.h>
#include "ngx_conversions.hpp"
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <type_traits>
#include <vector>

#define CHECK(expression) do { if (!(expression)) { \
    std::fprintf(stderr, "NGX probe line %d failed: %s\n", __LINE__, #expression); std::exit(2); \
} } while (0)

using R = NVSDK_NGX_Result;
using P = NVSDK_NGX_Parameter;
using H = NVSDK_NGX_Handle;
using D = NVSDK_NGX_FeatureDiscoveryInfo;
using Requirements = NVSDK_NGX_FeatureRequirement;
using Create = NVSDK_NGX_DLSS_Create_Params;
static_assert(std::is_same_v<decltype(&NVSDK_NGX_D3D12_GetFeatureRequirements), R(*)(IDXGIAdapter *, const D *, Requirements *)>);
static_assert(std::is_same_v<decltype(&NVSDK_NGX_VULKAN_GetFeatureRequirements), R(*)(VkInstance, VkPhysicalDevice, const D *, Requirements *)>);
static_assert(std::is_same_v<decltype(&NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements),
    R(*)(const D *, uint32_t *, VkExtensionProperties **)>);
static_assert(std::is_same_v<decltype(&NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements),
    R(*)(VkInstance, VkPhysicalDevice, const D *, uint32_t *, VkExtensionProperties **)>);
static_assert(std::is_same_v<decltype(&NGX_D3D12_CREATE_DLSS_EXT),
    R(*)(ID3D12GraphicsCommandList *, unsigned, unsigned, H **, P *, Create *)>);
static_assert(std::is_same_v<decltype(&NGX_VULKAN_CREATE_DLSS_EXT1),
    R(*)(VkDevice, VkCommandBuffer, unsigned, unsigned, H **, P *, Create *)>);
static_assert(std::is_same_v<decltype(&NGX_D3D12_EVALUATE_DLSS_EXT),
    R(*)(ID3D12GraphicsCommandList *, H *, P *, NVSDK_NGX_D3D12_DLSS_Eval_Params *)>);
static_assert(std::is_same_v<decltype(&NGX_VULKAN_EVALUATE_DLSS_EXT),
    R(*)(VkCommandBuffer, H *, P *, NVSDK_NGX_VK_DLSS_Eval_Params *)>);
static_assert(std::is_same_v<decltype(&NGX_DLSS_GET_OPTIMAL_SETTINGS),
    R(*)(P *, unsigned, unsigned, NVSDK_NGX_PerfQuality_Value, unsigned *, unsigned *, unsigned *,
        unsigned *, unsigned *, unsigned *, float *)>);
static_assert(std::is_same_v<decltype(&NGX_DLSS_GET_STATS_2), R(*)(P *, unsigned long long *, unsigned *, unsigned *)>);
static_assert(sizeof(NVSDK_NGX_DLSS_Create_Params::InEnableOutputSubrects) == 1);
static_assert(sizeof(NVSDK_NGX_Resource_VK::ReadWrite) == 1);
using Denoise = NVSDK_NGX_DLSSD_Create_Params;
static_assert(std::is_same_v<decltype(&NGX_D3D12_CREATE_DLSSD_EXT),
    R(*)(ID3D12GraphicsCommandList *, unsigned, unsigned, H **, P *, Denoise *)>);
static_assert(std::is_same_v<decltype(&NGX_VULKAN_CREATE_DLSSD_EXT1),
    R(*)(VkDevice, VkCommandBuffer, unsigned, unsigned, H **, P *, Denoise *)>);
static_assert(std::is_same_v<decltype(&NGX_D3D12_EVALUATE_DLSSD_EXT),
    R(*)(ID3D12GraphicsCommandList *, H *, P *, NVSDK_NGX_D3D12_DLSSD_Eval_Params *)>);
static_assert(std::is_same_v<decltype(&NGX_VULKAN_EVALUATE_DLSSD_EXT),
    R(*)(VkCommandBuffer, H *, P *, NVSDK_NGX_VK_DLSSD_Eval_Params *)>);
static_assert(std::is_same_v<decltype(&NGX_DLSSD_GET_OPTIMAL_SETTINGS), decltype(&NGX_DLSS_GET_OPTIMAL_SETTINGS)>);
static_assert(std::is_same_v<decltype(&NGX_DLSSD_GET_STATS_2), decltype(&NGX_DLSS_GET_STATS_2)>);

template<class T>
void checkFrame(const T &p) {
    CHECK(p.Feature.InSharpness == 0.125f);
    CHECK(p.InJitterOffsetX == -0.375f && p.InJitterOffsetY == 0.25f);
    CHECK(p.InRenderSubrectDimensions.Width == 1279 && p.InRenderSubrectDimensions.Height == 719);
    CHECK(p.InReset == 1 && p.InMVScaleX == 2.5f && p.InMVScaleY == -3.5f);
    CHECK(p.InColorSubrectBase.X == 1 && p.InColorSubrectBase.Y == 2);
    CHECK(p.InDepthSubrectBase.X == 3 && p.InDepthSubrectBase.Y == 4);
    CHECK(p.InMVSubrectBase.X == 5 && p.InMVSubrectBase.Y == 6);
    CHECK(p.InTranslucencySubrectBase.X == 7 && p.InTranslucencySubrectBase.Y == 8);
    CHECK(p.InBiasCurrentColorSubrectBase.X == 9 && p.InBiasCurrentColorSubrectBase.Y == 10);
    CHECK(p.InOutputSubrectBase.X == 11 && p.InOutputSubrectBase.Y == 12);
    CHECK(p.InPreExposure == 0.75f && p.InExposureScale == 1.25f && p.InFrameTimeDeltaInMsec == 16.5f);
    CHECK(p.InIndicatorInvertXAxis == 0 && p.InIndicatorInvertYAxis == 1);
    for (const auto *attr : p.GBufferSurface.pInAttrib) CHECK(!attr);
    CHECK(!p.pInMotionVectors3D && !p.pInIsParticleMask && !p.pInAnimatedTextureMask);
    CHECK(!p.pInDepthHighRes && !p.pInPositionViewSpace && !p.pInRayTracingHitDistance && !p.pInMotionVectorsReflections);
}

void checkImage(const NVSDK_NGX_Resource_VK *p, const CdlVkImage &i, bool writable) {
    CHECK(p && p->Type == NVSDK_NGX_RESOURCE_VK_TYPE_VK_IMAGEVIEW && p->ReadWrite == writable);
    const auto &v = p->Resource.ImageViewInfo;
    CHECK(v.Image == i.image && v.ImageView == i.view && v.Width == i.width && v.Height == i.height);
    CHECK(v.Format == i.format && v.SubresourceRange.aspectMask == i.aspectMask);
    CHECK(v.SubresourceRange.baseMipLevel == i.baseMipLevel && v.SubresourceRange.levelCount == i.levelCount);
    CHECK(v.SubresourceRange.baseArrayLayer == i.baseArrayLayer && v.SubresourceRange.layerCount == i.layerCount);
}

void conversions() {
    const wchar_t data[] = L"C:\\Temp\\\u96ea";
    const wchar_t features[] = L"D:\\Features";
    CdlProject project{"6ee54fc2-f9e3-43b1-91c2-fedc6515e5ab", "0.5.2", reinterpret_cast<const uint16_t *>(data),
                       reinterpret_cast<const uint16_t *>(features), 0, 1};
    cdl::Identity byProject(project);
    const auto &d = byProject.discovery;
    CHECK(d.SDKVersion == NVSDK_NGX_Version_API && d.FeatureID == NVSDK_NGX_Feature_SuperSampling);
    CHECK(d.Identifier.IdentifierType == NVSDK_NGX_Application_Identifier_Type_Project_Id);
    CHECK(d.Identifier.v.ProjectDesc.EngineType == NVSDK_NGX_ENGINE_TYPE_CUSTOM);
    CHECK(!std::strcmp(d.Identifier.v.ProjectDesc.EngineVersion, project.engineVersion));
    CHECK(!std::strcmp(d.Identifier.v.ProjectDesc.ProjectId, project.projectId));
    CHECK(!std::wcscmp(d.ApplicationDataPath, data) && d.FeatureInfo->PathListInfo.Length == 1);
    CHECK(!std::wcscmp(d.FeatureInfo->PathListInfo.Path[0], features));
    project.applicationId = 0xc000000000002003ULL;
    cdl::Identity byApp(project);
    CHECK(byApp.discovery.Identifier.IdentifierType == NVSDK_NGX_Application_Identifier_Type_Application_Id);
    CHECK(byApp.discovery.Identifier.v.ApplicationId == 0xc000000000002003ULL);
    const CdlCreate c{1280, 720, 1920, 1080, 2, 0x43, 11, 4, 12, 1, 0, 0};
    const auto creation = cdl::creation(c);
    CHECK(creation.Feature.InWidth == 1280 && creation.Feature.InHeight == 720);
    CHECK(creation.Feature.InTargetWidth == 1920 && creation.Feature.InTargetHeight == 1080);
    CHECK(creation.Feature.InPerfQualityValue == NVSDK_NGX_PerfQuality_Value_MaxQuality);
    CHECK(creation.InFeatureCreateFlags == (NVSDK_NGX_DLSS_Feature_Flags_IsHDR |
        NVSDK_NGX_DLSS_Feature_Flags_MVLowRes | NVSDK_NGX_DLSS_Feature_Flags_AutoExposure));
    CHECK(creation.InEnableOutputSubrects);
    CHECK(!std::strcmp(cdl::presetKey(0), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Performance));
    CHECK(!std::strcmp(cdl::presetKey(1), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Balanced));
    CHECK(!std::strcmp(cdl::presetKey(2), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Quality));
    CHECK(!std::strcmp(cdl::presetKey(3), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_UltraPerformance));
    CHECK(!std::strcmp(cdl::presetKey(4), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_UltraQuality));
    CHECK(!std::strcmp(cdl::presetKey(5), NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_DLAA));
    CHECK(!cdl::presetKey(-1));

    const CdlFrame frame{1279, 719, -0.375f, 0.25f, 2.5f, -3.5f, 0.75f, 1.25f, 16.5f, 0.125f,
                         1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 1, 0, 1};
    // Addresses identify distinct storage only. No driver receives these fixtures.
    int ids[24]{};
    CdlD3D12Images dx{&ids[0], &ids[1], &ids[2], &ids[3], &ids[4], &ids[5], &ids[6]};
    const auto d3d = cdl::d3d12Frame(frame, dx);
    checkFrame(d3d);
    CHECK(d3d.Feature.pInColor == dx.color && d3d.Feature.pInOutput == dx.output);
    CHECK(d3d.pInDepth == dx.depth && d3d.pInMotionVectors == dx.motion);
    CHECK(d3d.pInExposureTexture == dx.exposure && d3d.pInBiasCurrentColorMask == dx.bias);
    CHECK(d3d.pInTransparencyMask == dx.transparency);

    auto image = [&](uint32_t n) {
        return CdlVkImage{&ids[n], &ids[n + 8], VK_FORMAT_R16G16B16A16_SFLOAT,
            1280 + n, 720 + n, VK_IMAGE_ASPECT_COLOR_BIT, n + 1, n + 2, n + 3, n + 4};
    };
    CdlVkImages vk{image(0), image(1), image(2), image(3), image(4), image(5), image(6)};
    vk.depth.format = VK_FORMAT_D32_SFLOAT;
    vk.depth.aspectMask = VK_IMAGE_ASPECT_DEPTH_BIT;
    cdl::VulkanImages storage;
    auto v = storage.evaluate(frame, vk);
    checkFrame(v);
    checkImage(v.Feature.pInColor, vk.color, false);
    checkImage(v.Feature.pInOutput, vk.output, true);
    checkImage(v.pInDepth, vk.depth, false);
    checkImage(v.pInMotionVectors, vk.motion, false);
    checkImage(v.pInExposureTexture, vk.exposure, false);
    checkImage(v.pInBiasCurrentColorMask, vk.bias, false);
    checkImage(v.pInTransparencyMask, vk.transparency, false);
    vk.exposure = vk.bias = vk.transparency = {};
    v = storage.evaluate(frame, vk);
    CHECK(!v.pInExposureTexture && !v.pInBiasCurrentColorMask && !v.pInTransparencyMask);

    project.featureId = 13;
    cdl::Identity reconstruction(project);
    CHECK(reconstruction.discovery.FeatureID == NVSDK_NGX_Feature_RayReconstruction);
    auto rr = cdl::denoiseCreation(c);
    CHECK(rr.InDenoiseMode == NVSDK_NGX_DLSS_Denoise_Mode_DLUnified);
    CHECK(rr.InRoughnessMode == NVSDK_NGX_DLSS_Roughness_Mode_Unpacked && rr.InUseHWDepth == NVSDK_NGX_DLSS_Depth_Type_HW);
    CHECK(rr.InWidth == 1280 && rr.InHeight == 720 && rr.InTargetWidth == 1920 && rr.InTargetHeight == 1080);
    CHECK(rr.InPerfQualityValue == NVSDK_NGX_PerfQuality_Value_MaxQuality && rr.InFeatureCreateFlags == 0x43 && rr.InEnableOutputSubrects);
    auto packed = c;
    packed.packedRoughness = packed.linearDepth = 1;
    rr = cdl::denoiseCreation(packed);
    CHECK(rr.InRoughnessMode == NVSDK_NGX_DLSS_Roughness_Mode_Packed && rr.InUseHWDepth == NVSDK_NGX_DLSS_Depth_Type_Linear);
    CHECK(!std::strcmp(cdl::presetKey(0, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Performance));
    CHECK(!std::strcmp(cdl::presetKey(1, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Balanced));
    CHECK(!std::strcmp(cdl::presetKey(2, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Quality));
    CHECK(!std::strcmp(cdl::presetKey(3, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_UltraPerformance));
    CHECK(!std::strcmp(cdl::presetKey(4, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_UltraQuality));
    CHECK(!std::strcmp(cdl::presetKey(5, true), NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_DLAA));
    CdlD3D12Denoise dr{dx, &ids[7], &ids[8], &ids[9], &ids[10], &ids[11], &ids[12], {}, {}};
    dr.worldToView[9] = -3.25f;
    dr.viewToClip[4] = 1.625f;
    const auto rd = cdl::d3d12Denoise(frame, dr);
    CHECK(rd.pInColor == dx.color && rd.pInOutput == dx.output && rd.pInDepth == dx.depth && rd.pInMotionVectors == dx.motion);
    CHECK(rd.pInDiffuseAlbedo == dr.diffuseAlbedo && rd.pInSpecularAlbedo == dr.specularAlbedo);
    CHECK(rd.pInNormals == dr.normals && rd.pInRoughness == dr.roughness);
    CHECK(rd.pInDiffuseHitDistance == dr.diffuseHitDistance && rd.pInSpecularHitDistance == dr.specularHitDistance);
    CHECK(rd.pInBiasCurrentColorMask == dx.bias && rd.pInExposureTexture == dx.exposure);
    CHECK(rd.pInWorldToViewMatrix[9] == -3.25f && rd.pInViewToClipMatrix[4] == 1.625f);
    CHECK(rd.InJitterOffsetX == -.375f && rd.InJitterOffsetY == .25f && rd.InReset == 1);
    CHECK(rd.InFrameTimeDeltaInMsec == 16.5f && rd.InMVScaleX == 2.5f && rd.InMVScaleY == -3.5f);
    CHECK(!rd.pInAlpha && !rd.pInOutputAlpha && !rd.pInScreenSpaceRefractionGuide && !rd.pInDepthOfFieldGuide);
    CdlVkDenoise vr{vk, image(7), image(8), image(9), image(10), image(11), image(12), {}, {}};
    auto rv = storage.denoise(frame, vr);
    checkImage(rv.pInColor, vk.color, false);
    checkImage(rv.pInOutput, vk.output, true);
    checkImage(rv.pInDepth, vk.depth, false);
    checkImage(rv.pInMotionVectors, vk.motion, false);
    checkImage(rv.pInDiffuseAlbedo, vr.diffuseAlbedo, false);
    checkImage(rv.pInSpecularAlbedo, vr.specularAlbedo, false);
    checkImage(rv.pInNormals, vr.normals, false);
    checkImage(rv.pInRoughness, vr.roughness, false);
    checkImage(rv.pInDiffuseHitDistance, vr.diffuseHitDistance, false);
    checkImage(rv.pInSpecularHitDistance, vr.specularHitDistance, false);
    CHECK(rv.pInWorldToViewMatrix == vr.worldToView && rv.pInViewToClipMatrix == vr.viewToClip);
    CHECK(rv.InPreExposure == .75f && rv.InExposureScale == 1.25f && rv.InReset == 1);
    vr.roughness = vr.diffuseHitDistance = vr.specularHitDistance = {};
    rv = storage.denoise(frame, vr);
    CHECK(!rv.pInRoughness && !rv.pInDiffuseHitDistance && !rv.pInSpecularHitDistance);
}

template<class T>
constexpr const char *fieldType() {
    if constexpr (std::is_same_v<T, uint32_t>) return "uint32_t";
    if constexpr (std::is_same_v<T, uint8_t>) return "uint8_t";
    if constexpr (std::is_same_v<T, uint64_t>) return "uint64_t";
    if constexpr (std::is_same_v<T, int32_t>) return "int32_t";
    if constexpr (std::is_same_v<T, float>) return "float";
    if constexpr (std::is_same_v<T, void *>) return "void*";
    if constexpr (std::is_same_v<T, char *> || std::is_same_v<T, const char *>) return "char*";
    if constexpr (std::is_same_v<T, const uint16_t *>) return "uint16_t*";
    if constexpr (std::is_same_v<T, char[256]>) return "char[256]";
    if constexpr (std::is_same_v<T, CdlVkImage>) return "struct_CdlVkImage";
    if constexpr (std::is_same_v<T, CdlD3D12Images>) return "struct_CdlD3D12Images";
    if constexpr (std::is_same_v<T, CdlVkImages>) return "struct_CdlVkImages";
    if constexpr (std::is_same_v<T, float[16]>) return "float[16]";
    return nullptr;
}

template<class Ret, class... Args>
void function(const char *name, Ret(*)(Args...)) {
    static_assert((std::is_pointer_v<Args> && ...));
    static_assert(std::is_same_v<Ret, uint32_t> || std::is_same_v<Ret, uint64_t> || std::is_same_v<Ret, const char *>);
    const char kind = std::is_pointer_v<Ret> ? 'P' : (sizeof(Ret) == 4 ? 'I' : 'L');
    std::printf("FUNCTION %s %c %zu\n", name, kind, sizeof...(Args));
}

struct Probe {
    FILE *input;
    std::vector<unsigned char> bytes;
    size_t stride = 0;

    static unsigned char pattern(size_t i) { return static_cast<unsigned char>(0x80 + ((i * 43 + 17) % 125)); }

    template<class T>
    void record(const char *name) {
        stride = sizeof(T);
        bytes.resize(2 * stride);
        if (input) {
            CHECK(std::fread(bytes.data(), 1, bytes.size(), input) == bytes.size());
            return;
        }
        std::printf("STRUCT %s %zu %zu ", name, sizeof(T), alignof(T));
        for (size_t i = 0; i < bytes.size(); ++i) std::printf("%02x", pattern(i));
        std::puts("");
    }

    template<class F>
    void field(const char *recordName, const char *name, size_t offset) {
        static_assert(fieldType<F>() != nullptr, "Unclassified bridge field");
        if (input) {
            for (size_t base : {size_t(0), stride}) {
                for (size_t i = base + offset; i < base + offset + sizeof(F); ++i)
                    CHECK(bytes[i] == (pattern(i) ^ 0x80));
            }
            return;
        }
        std::printf("FIELD %s %s %zu %zu %zu %s\n", recordName, name, offset, sizeof(F), alignof(F), fieldType<F>());
    }
};

int main(int argc, char **argv) {
    conversions();
    FILE *input = nullptr;
    if (argc == 2) CHECK(fopen_s(&input, argv[1], "rb") == 0);
    Probe probe{input, {}, 0};
#define RECORD(T) probe.record<T>(#T);
#define FIELD(T, f) probe.field<decltype(T::f)>(#T, #f, offsetof(T, f));
#define FUNCTION(name) if (!input) function(#name, static_cast<decltype(&name)>(nullptr));
#include "abi_declarations.inc"
#undef RECORD
#undef FIELD
#undef FUNCTION
    if (input) {
        CHECK(std::fgetc(input) == EOF);
        std::fclose(input);
        return 0;
    }
#define VALUE(label, native) std::printf("VALUE " #label " %u\n", static_cast<unsigned int>(native))
    VALUE(ABI, CDL_ABI_VERSION);
    VALUE(SUPER_RESOLUTION, NVSDK_NGX_Feature_SuperSampling);
    VALUE(RAY_RECONSTRUCTION, NVSDK_NGX_Feature_RayReconstruction);
    VALUE(RR_DEFAULT, NVSDK_NGX_RayReconstruction_Hint_Render_Preset_Default);
    VALUE(RR_D, NVSDK_NGX_RayReconstruction_Hint_Render_Preset_D);
    VALUE(RR_E, NVSDK_NGX_RayReconstruction_Hint_Render_Preset_E);
    VALUE(RR_F, NVSDK_NGX_RayReconstruction_Hint_Render_Preset_F);
    VALUE(API, NVSDK_NGX_Version_API);
    VALUE(SDK, CDL_SDK_VERSION);
    VALUE(EXTENSION_NAME_SIZE, VK_MAX_EXTENSION_NAME_SIZE);
    VALUE(PERFORMANCE, NVSDK_NGX_PerfQuality_Value_MaxPerf);
    VALUE(BALANCED, NVSDK_NGX_PerfQuality_Value_Balanced);
    VALUE(QUALITY, NVSDK_NGX_PerfQuality_Value_MaxQuality);
    VALUE(ULTRA_PERFORMANCE, NVSDK_NGX_PerfQuality_Value_UltraPerformance);
    VALUE(ULTRA_QUALITY, NVSDK_NGX_PerfQuality_Value_UltraQuality);
    VALUE(DLAA, NVSDK_NGX_PerfQuality_Value_DLAA);
    VALUE(DEFAULT, NVSDK_NGX_DLSS_Hint_Render_Preset_Default);
    VALUE(J, NVSDK_NGX_DLSS_Hint_Render_Preset_J);
    VALUE(K, NVSDK_NGX_DLSS_Hint_Render_Preset_K);
    VALUE(L, NVSDK_NGX_DLSS_Hint_Render_Preset_L);
    VALUE(M, NVSDK_NGX_DLSS_Hint_Render_Preset_M);
    VALUE(HDR, NVSDK_NGX_DLSS_Feature_Flags_IsHDR);
    VALUE(MV_LOW_RES, NVSDK_NGX_DLSS_Feature_Flags_MVLowRes);
    VALUE(MV_JITTERED, NVSDK_NGX_DLSS_Feature_Flags_MVJittered);
    VALUE(DEPTH_INVERTED, NVSDK_NGX_DLSS_Feature_Flags_DepthInverted);
    VALUE(AUTO_EXPOSURE, NVSDK_NGX_DLSS_Feature_Flags_AutoExposure);
    VALUE(ALPHA_UPSCALING, NVSDK_NGX_DLSS_Feature_Flags_AlphaUpscaling);
    VALUE(SUCCESS, NVSDK_NGX_Result_Success);
    VALUE(FAIL, NVSDK_NGX_Result_Fail);
    VALUE(FEATURE_NOT_SUPPORTED, NVSDK_NGX_Result_FAIL_FeatureNotSupported);
    VALUE(PLATFORM_ERROR, NVSDK_NGX_Result_FAIL_PlatformError);
    VALUE(FEATURE_ALREADY_EXISTS, NVSDK_NGX_Result_FAIL_FeatureAlreadyExists);
    VALUE(FEATURE_NOT_FOUND, NVSDK_NGX_Result_FAIL_FeatureNotFound);
    VALUE(INVALID_PARAMETER, NVSDK_NGX_Result_FAIL_InvalidParameter);
    VALUE(SCRATCH_BUFFER_TOO_SMALL, NVSDK_NGX_Result_FAIL_ScratchBufferTooSmall);
    VALUE(NOT_INITIALIZED, NVSDK_NGX_Result_FAIL_NotInitialized);
    VALUE(UNSUPPORTED_INPUT_FORMAT, NVSDK_NGX_Result_FAIL_UnsupportedInputFormat);
    VALUE(RW_FLAG_MISSING, NVSDK_NGX_Result_FAIL_RWFlagMissing);
    VALUE(MISSING_INPUT, NVSDK_NGX_Result_FAIL_MissingInput);
    VALUE(UNABLE_TO_INITIALIZE_FEATURE, NVSDK_NGX_Result_FAIL_UnableToInitializeFeature);
    VALUE(OUT_OF_DATE, NVSDK_NGX_Result_FAIL_OutOfDate);
    VALUE(OUT_OF_GPU_MEMORY, NVSDK_NGX_Result_FAIL_OutOfGPUMemory);
    VALUE(UNSUPPORTED_FORMAT, NVSDK_NGX_Result_FAIL_UnsupportedFormat);
    VALUE(UNABLE_TO_WRITE_TO_APP_DATA_PATH, NVSDK_NGX_Result_FAIL_UnableToWriteToAppDataPath);
    VALUE(UNSUPPORTED_PARAMETER, NVSDK_NGX_Result_FAIL_UnsupportedParameter);
    VALUE(DENIED, NVSDK_NGX_Result_FAIL_Denied);
    VALUE(NOT_IMPLEMENTED, NVSDK_NGX_Result_FAIL_NotImplemented);
    VALUE(CDL_OK, CDL_OK);
    VALUE(CDL_BAD_ARGUMENT, CDL_BAD_ARGUMENT);
    VALUE(CDL_WRONG_OWNER, CDL_WRONG_OWNER);
    VALUE(CDL_IN_USE, CDL_IN_USE);
    VALUE(CDL_BAD_OUTPUT, CDL_BAD_OUTPUT);
    VALUE(CDL_EXCEPTION, CDL_EXCEPTION);
    VALUE(CDL_CAPACITY, CDL_CAPACITY);
    VALUE(SUPPORT_SUPPORTED, NVSDK_NGX_FeatureSupportResult_Supported);
    VALUE(SUPPORT_CHECK_NOT_PRESENT, NVSDK_NGX_FeatureSupportResult_CheckNotPresent);
    VALUE(SUPPORT_DRIVER_VERSION_UNSUPPORTED, NVSDK_NGX_FeatureSupportResult_DriverVersionUnsupported);
    VALUE(SUPPORT_ADAPTER_UNSUPPORTED, NVSDK_NGX_FeatureSupportResult_AdapterUnsupported);
    VALUE(SUPPORT_OS_VERSION_BELOW_MINIMUM_SUPPORTED, NVSDK_NGX_FeatureSupportResult_OSVersionBelowMinimumSupported);
    VALUE(SUPPORT_NOT_IMPLEMENTED, NVSDK_NGX_FeatureSupportResult_NotImplemented);
    for (uint32_t r : {0u, 1u, 2u, 0xbad00001u, 0xbadfffffu, 0xbae00001u, 0xffffffffu})
        std::printf("RESULT %u %d\n", r, NVSDK_NGX_SUCCEED(r));
}
