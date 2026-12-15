/* SPDX-License-Identifier: Apache-2.0 */
#pragma once
#include "caelum_dlss_ngx.h"
#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <vulkan/vulkan.h>
#include <nvsdk_ngx_helpers.h>
#include <nvsdk_ngx_helpers_vk.h>
#include <nvsdk_ngx_helpers_dlssd_d3d.h>
#include <nvsdk_ngx_helpers_dlssd_vk.h>
#include <string>

static_assert(sizeof(void *) == 8 && sizeof(wchar_t) == 2 && sizeof(NVSDK_NGX_Result) == 4);
static_assert(NVSDK_NGX_Version_API == 0x15 && VK_HEADER_VERSION == 365);
static_assert(VK_MAX_EXTENSION_NAME_SIZE == CDL_EXTENSION_NAME_SIZE);

namespace cdl {

// The common-info path array is referenced by address. Keep its backing
// strings and the array at stable addresses through device shutdown.
struct Identity {
    std::string id;
    std::string engine;
    std::wstring data;
    std::wstring features;
    const wchar_t *featurePath;
    NVSDK_NGX_FeatureCommonInfo common{};
    NVSDK_NGX_FeatureDiscoveryInfo discovery{};

    explicit Identity(const CdlProject &p)
        : id(p.applicationId ? "" : p.projectId), engine(p.applicationId ? "" : p.engineVersion),
          data(reinterpret_cast<const wchar_t *>(p.dataPath)),
          features(reinterpret_cast<const wchar_t *>(p.featurePath)), featurePath(features.c_str()) {
        common.PathListInfo = {&featurePath, 1};
        discovery.SDKVersion = NVSDK_NGX_Version_API;
        discovery.FeatureID = static_cast<NVSDK_NGX_Feature>(p.featureId);
        discovery.ApplicationDataPath = data.c_str();
        discovery.FeatureInfo = &common;
        auto &identifier = discovery.Identifier;
        if (p.applicationId) {
            identifier.IdentifierType = NVSDK_NGX_Application_Identifier_Type_Application_Id;
            identifier.v.ApplicationId = p.applicationId;
        } else {
            identifier.IdentifierType = NVSDK_NGX_Application_Identifier_Type_Project_Id;
            identifier.v.ProjectDesc = {id.c_str(), NVSDK_NGX_ENGINE_TYPE_CUSTOM, engine.c_str()};
        }
    }
    Identity(const Identity &) = delete;
    Identity &operator=(const Identity &) = delete;
};

inline const char *presetKey(int32_t quality, bool denoise = false) {
    if (denoise) {
        switch (quality) {
            case NVSDK_NGX_PerfQuality_Value_MaxPerf: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Performance;
            case NVSDK_NGX_PerfQuality_Value_Balanced: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Balanced;
            case NVSDK_NGX_PerfQuality_Value_MaxQuality: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_Quality;
            case NVSDK_NGX_PerfQuality_Value_UltraPerformance: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_UltraPerformance;
            case NVSDK_NGX_PerfQuality_Value_UltraQuality: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_UltraQuality;
            case NVSDK_NGX_PerfQuality_Value_DLAA: return NVSDK_NGX_Parameter_RayReconstruction_Hint_Render_Preset_DLAA;
            default: return nullptr;
        }
    }
    switch (quality) {
        case NVSDK_NGX_PerfQuality_Value_MaxPerf: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Performance;
        case NVSDK_NGX_PerfQuality_Value_Balanced: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Balanced;
        case NVSDK_NGX_PerfQuality_Value_MaxQuality: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Quality;
        case NVSDK_NGX_PerfQuality_Value_UltraPerformance: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_UltraPerformance;
        case NVSDK_NGX_PerfQuality_Value_UltraQuality: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_UltraQuality;
        case NVSDK_NGX_PerfQuality_Value_DLAA: return NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_DLAA;
        default: return nullptr;
    }
}

inline NVSDK_NGX_DLSS_Create_Params creation(const CdlCreate &c) {
    NVSDK_NGX_DLSS_Create_Params p{};
    p.Feature = {c.renderWidth, c.renderHeight, c.outputWidth, c.outputHeight,
                 static_cast<NVSDK_NGX_PerfQuality_Value>(c.quality)};
    p.InFeatureCreateFlags = static_cast<int>(c.flags);
    p.InEnableOutputSubrects = c.outputSubrects != 0;
    return p;
}

inline NVSDK_NGX_DLSSD_Create_Params denoiseCreation(const CdlCreate &c) {
    NVSDK_NGX_DLSSD_Create_Params p{};
    p.InDenoiseMode = NVSDK_NGX_DLSS_Denoise_Mode_DLUnified;
    p.InRoughnessMode = c.packedRoughness ? NVSDK_NGX_DLSS_Roughness_Mode_Packed : NVSDK_NGX_DLSS_Roughness_Mode_Unpacked;
    p.InUseHWDepth = c.linearDepth ? NVSDK_NGX_DLSS_Depth_Type_Linear : NVSDK_NGX_DLSS_Depth_Type_HW;
    p.InWidth = c.renderWidth;
    p.InHeight = c.renderHeight;
    p.InTargetWidth = c.outputWidth;
    p.InTargetHeight = c.outputHeight;
    p.InPerfQualityValue = static_cast<NVSDK_NGX_PerfQuality_Value>(c.quality);
    p.InFeatureCreateFlags = static_cast<int>(c.flags);
    p.InEnableOutputSubrects = c.outputSubrects != 0;
    return p;
}

template<class T>
inline void frame(T &p, const CdlFrame &f) {
    p.InJitterOffsetX = f.jitterX;
    p.InJitterOffsetY = f.jitterY;
    p.InRenderSubrectDimensions = {f.renderWidth, f.renderHeight};
    p.InReset = f.reset;
    p.InMVScaleX = f.mvScaleX;
    p.InMVScaleY = f.mvScaleY;
    p.InColorSubrectBase = {f.colorX, f.colorY};
    p.InDepthSubrectBase = {f.depthX, f.depthY};
    p.InMVSubrectBase = {f.motionX, f.motionY};
    p.InTranslucencySubrectBase = {f.transparencyX, f.transparencyY};
    p.InBiasCurrentColorSubrectBase = {f.biasX, f.biasY};
    p.InOutputSubrectBase = {f.outputX, f.outputY};
    p.InPreExposure = f.preExposure;
    p.InExposureScale = f.exposureScale;
    p.InIndicatorInvertXAxis = f.invertIndicatorX;
    p.InIndicatorInvertYAxis = f.invertIndicatorY;
    p.InFrameTimeDeltaInMsec = f.frameTimeMs;
}

inline NVSDK_NGX_D3D12_DLSS_Eval_Params d3d12Frame(const CdlFrame &f, const CdlD3D12Images &r) {
    NVSDK_NGX_D3D12_DLSS_Eval_Params p{};
    frame(p, f);
    p.Feature.InSharpness = f.sharpness;
    p.Feature.pInColor = static_cast<ID3D12Resource *>(r.color);
    p.Feature.pInOutput = static_cast<ID3D12Resource *>(r.output);
    p.pInDepth = static_cast<ID3D12Resource *>(r.depth);
    p.pInMotionVectors = static_cast<ID3D12Resource *>(r.motion);
    p.pInExposureTexture = static_cast<ID3D12Resource *>(r.exposure);
    p.pInBiasCurrentColorMask = static_cast<ID3D12Resource *>(r.bias);
    p.pInTransparencyMask = static_cast<ID3D12Resource *>(r.transparency);
    return p;
}

inline NVSDK_NGX_D3D12_DLSSD_Eval_Params d3d12Denoise(const CdlFrame &f, CdlD3D12Denoise &r) {
    NVSDK_NGX_D3D12_DLSSD_Eval_Params p{};
    frame(p, f);
    p.pInWorldToViewMatrix = r.worldToView;
    p.pInViewToClipMatrix = r.viewToClip;
    p.pInColor = static_cast<ID3D12Resource *>(r.images.color);
    p.pInOutput = static_cast<ID3D12Resource *>(r.images.output);
    p.pInDepth = static_cast<ID3D12Resource *>(r.images.depth);
    p.pInMotionVectors = static_cast<ID3D12Resource *>(r.images.motion);
    p.pInExposureTexture = static_cast<ID3D12Resource *>(r.images.exposure);
    p.pInBiasCurrentColorMask = static_cast<ID3D12Resource *>(r.images.bias);
    p.pInDiffuseAlbedo = static_cast<ID3D12Resource *>(r.diffuseAlbedo);
    p.pInSpecularAlbedo = static_cast<ID3D12Resource *>(r.specularAlbedo);
    p.pInNormals = static_cast<ID3D12Resource *>(r.normals);
    p.pInRoughness = static_cast<ID3D12Resource *>(r.roughness);
    p.pInDiffuseHitDistance = static_cast<ID3D12Resource *>(r.diffuseHitDistance);
    p.pInSpecularHitDistance = static_cast<ID3D12Resource *>(r.specularHitDistance);
    return p;
}

inline NVSDK_NGX_Resource_VK *image(NVSDK_NGX_Resource_VK &storage, const CdlVkImage &i, bool writable) {
    if (!i.image) return nullptr;
    const VkImageSubresourceRange range{i.aspectMask, i.baseMipLevel, i.levelCount, i.baseArrayLayer, i.layerCount};
    storage = NVSDK_NGX_Create_ImageView_Resource_VK(static_cast<VkImageView>(i.view),
        static_cast<VkImage>(i.image), range, static_cast<VkFormat>(i.format), i.width, i.height, writable);
    return &storage;
}

// NGX's writable parameter table holds pointers to these records.
struct VulkanImages {
    NVSDK_NGX_Resource_VK color{}, depth{}, motion{}, output{}, exposure{}, bias{}, transparency{};
    NVSDK_NGX_VK_DLSS_Eval_Params evaluate(const CdlFrame &f, const CdlVkImages &r) {
        NVSDK_NGX_VK_DLSS_Eval_Params p{};
        frame(p, f);
        p.Feature.InSharpness = f.sharpness;
        p.Feature.pInColor = image(color, r.color, false);
        p.Feature.pInOutput = image(output, r.output, true);
        p.pInDepth = image(depth, r.depth, false);
        p.pInMotionVectors = image(motion, r.motion, false);
        p.pInExposureTexture = image(exposure, r.exposure, false);
        p.pInBiasCurrentColorMask = image(bias, r.bias, false);
        p.pInTransparencyMask = image(transparency, r.transparency, false);
        return p;
    }
    NVSDK_NGX_Resource_VK diffuse{}, specular{}, normals{}, roughness{}, diffuseHit{}, specularHit{};
    NVSDK_NGX_VK_DLSSD_Eval_Params denoise(const CdlFrame &f, CdlVkDenoise &r) {
        NVSDK_NGX_VK_DLSSD_Eval_Params p{};
        frame(p, f);
        p.pInWorldToViewMatrix = r.worldToView;
        p.pInViewToClipMatrix = r.viewToClip;
        p.pInColor = image(color, r.images.color, false);
        p.pInOutput = image(output, r.images.output, true);
        p.pInDepth = image(depth, r.images.depth, false);
        p.pInMotionVectors = image(motion, r.images.motion, false);
        p.pInExposureTexture = image(exposure, r.images.exposure, false);
        p.pInBiasCurrentColorMask = image(bias, r.images.bias, false);
        p.pInDiffuseAlbedo = image(diffuse, r.diffuseAlbedo, false);
        p.pInSpecularAlbedo = image(specular, r.specularAlbedo, false);
        p.pInNormals = image(normals, r.normals, false);
        p.pInRoughness = image(roughness, r.roughness, false);
        p.pInDiffuseHitDistance = image(diffuseHit, r.diffuseHitDistance, false);
        p.pInSpecularHitDistance = image(specularHit, r.specularHitDistance, false);
        return p;
    }
};
}
