// Independent Windows x64 oracle. Never include Caelum's projection here.
#define NOMINMAX
#include <windows.h>
#include <xess/xess.h>
#include <xess/xess_d3d12.h>
#include <xess/xess_vk.h>

#ifndef CAELUM_XESS_AST
using ProbeResult = xess_result_t;
using Version = xess_version_t;
using VersionFunction = decltype(&xessGetVersion);
constexpr auto versionSymbol = "xessGetVersion";
xess_quality_settings_t enumSample(xess_quality_settings_t, bool reverse) {
    return reverse ? XESS_QUALITY_SETTING_AA : XESS_QUALITY_SETTING_PERFORMANCE;
}
VkFormat enumSample(VkFormat, bool reverse) {
    return reverse ? VK_FORMAT_R16G16_SFLOAT : VK_FORMAT_R32_SFLOAT;
}
#include "abi_common.hpp"
static_assert(sizeof(VkFormat) == 4 && std::is_signed_v<std::underlying_type_t<VkFormat>>);
static_assert(std::is_same_v<xess_app_log_callback_t, void (*)(const char*, xess_logging_level_t)>);

template<class T>
constexpr const char* fieldType() {
#define TYPE(TY) if constexpr (std::is_same_v<T, TY>) return #TY
    TYPE(uint16_t);
    TYPE(uint32_t);
    TYPE(uint64_t);
    TYPE(float);
    TYPE(xess_quality_settings_t);
    TYPE(xess_2d_t);
    TYPE(xess_vk_image_view_info);
    TYPE(VkImageSubresourceRange);
    TYPE(VkFormat);
    TYPE(VkImageView);
    TYPE(VkImage);
    TYPE(VkDeviceMemory);
    TYPE(VkPipelineCache);
    TYPE(ID3D12Resource*);
    TYPE(ID3D12DescriptorHeap*);
    TYPE(ID3D12Heap*);
    TYPE(ID3D12PipelineLibrary*);
#undef TYPE
    return nullptr;
}

void symbols() {
    using Context = xess_context_handle_t;
    SYMBOL(xessGetVersion, xess_version_t*);
    SYMBOL(xessGetIntelXeFXVersion, Context, xess_version_t*);
    SYMBOL(xessGetProperties, Context, const xess_2d_t*, xess_properties_t*);
    SYMBOL(xessGetInputResolution, Context, const xess_2d_t*, xess_quality_settings_t, xess_2d_t*);
    SYMBOL(xessGetOptimalInputResolution, Context, const xess_2d_t*, xess_quality_settings_t, xess_2d_t*, xess_2d_t*, xess_2d_t*);
    SYMBOL(xessGetJitterScale, Context, float*, float*);
    SYMBOL(xessGetVelocityScale, Context, float*, float*);
    SYMBOL(xessDestroyContext, Context);
    SYMBOL(xessSetJitterScale, Context, float, float);
    SYMBOL(xessSetVelocityScale, Context, float, float);
    SYMBOL(xessSetExposureMultiplier, Context, float);
    SYMBOL(xessGetExposureMultiplier, Context, float*);
    SYMBOL(xessSetMaxResponsiveMaskValue, Context, float);
    SYMBOL(xessGetMaxResponsiveMaskValue, Context, float*);
    SYMBOL(xessSetLoggingCallback, Context, xess_logging_level_t, xess_app_log_callback_t);
    SYMBOL(xessIsOptimalDriver, Context);
    SYMBOL(xessForceLegacyScaleFactors, Context, bool);
    SYMBOL(xessGetPipelineBuildStatus, Context);
    SYMBOL(xessD3D12CreateContext, ID3D12Device*, Context*);
    SYMBOL(xessD3D12BuildPipelines, Context, ID3D12PipelineLibrary*, bool, uint32_t);
    SYMBOL(xessD3D12Init, Context, const xess_d3d12_init_params_t*);
    SYMBOL(xessD3D12GetInitParams, Context, xess_d3d12_init_params_t*);
    SYMBOL(xessD3D12Execute, Context, ID3D12GraphicsCommandList*, const xess_d3d12_execute_params_t*);
    SYMBOL(xessVKGetRequiredInstanceExtensions, uint32_t*, const char* const**, uint32_t*);
    SYMBOL(xessVKGetRequiredDeviceExtensions, VkInstance, VkPhysicalDevice, uint32_t*, const char* const**);
    SYMBOL(xessVKGetRequiredDeviceFeatures, VkInstance, VkPhysicalDevice, void**);
    SYMBOL(xessVKCreateContext, VkInstance, VkPhysicalDevice, VkDevice, Context*);
    SYMBOL(xessVKBuildPipelines, Context, VkPipelineCache, bool, uint32_t);
    SYMBOL(xessVKInit, Context, const xess_vk_init_params_t*);
    SYMBOL(xessVKGetInitParams, Context, xess_vk_init_params_t*);
    SYMBOL(xessVKExecute, Context, VkCommandBuffer, const xess_vk_execute_params_t*);
}

void constants() {
    ENUM(xess_quality_settings_t);
    ENUM(xess_init_flags_t);
    ENUM(xess_result_t);
    ENUM(xess_logging_level_t);
    VALUE(XESS_QUALITY_SETTING_ULTRA_PERFORMANCE);
    VALUE(XESS_QUALITY_SETTING_PERFORMANCE);
    VALUE(XESS_QUALITY_SETTING_BALANCED);
    VALUE(XESS_QUALITY_SETTING_QUALITY);
    VALUE(XESS_QUALITY_SETTING_ULTRA_QUALITY);
    VALUE(XESS_QUALITY_SETTING_ULTRA_QUALITY_PLUS);
    VALUE(XESS_QUALITY_SETTING_AA);
    VALUE(XESS_INIT_FLAG_NONE);
    VALUE(XESS_INIT_FLAG_HIGH_RES_MV);
    VALUE(XESS_INIT_FLAG_INVERTED_DEPTH);
    VALUE(XESS_INIT_FLAG_EXPOSURE_SCALE_TEXTURE);
    VALUE(XESS_INIT_FLAG_RESPONSIVE_PIXEL_MASK);
    VALUE(XESS_INIT_FLAG_USE_NDC_VELOCITY);
    VALUE(XESS_INIT_FLAG_EXTERNAL_DESCRIPTOR_HEAP);
    VALUE(XESS_INIT_FLAG_LDR_INPUT_COLOR);
    VALUE(XESS_INIT_FLAG_JITTERED_MV);
    VALUE(XESS_INIT_FLAG_ENABLE_AUTOEXPOSURE);
    VALUE(XESS_RESULT_WARNING_NONEXISTING_FOLDER);
    VALUE(XESS_RESULT_WARNING_OLD_DRIVER);
    VALUE(XESS_RESULT_SUCCESS);
    VALUE(XESS_RESULT_ERROR_UNSUPPORTED_DEVICE);
    VALUE(XESS_RESULT_ERROR_UNSUPPORTED_DRIVER);
    VALUE(XESS_RESULT_ERROR_UNINITIALIZED);
    VALUE(XESS_RESULT_ERROR_INVALID_ARGUMENT);
    VALUE(XESS_RESULT_ERROR_DEVICE_OUT_OF_MEMORY);
    VALUE(XESS_RESULT_ERROR_DEVICE);
    VALUE(XESS_RESULT_ERROR_NOT_IMPLEMENTED);
    VALUE(XESS_RESULT_ERROR_INVALID_CONTEXT);
    VALUE(XESS_RESULT_ERROR_OPERATION_IN_PROGRESS);
    VALUE(XESS_RESULT_ERROR_UNSUPPORTED);
    VALUE(XESS_RESULT_ERROR_CANT_LOAD_LIBRARY);
    VALUE(XESS_RESULT_ERROR_WRONG_CALL_ORDER);
    VALUE(XESS_RESULT_ERROR_UNKNOWN);
    VALUE(XESS_LOGGING_LEVEL_DEBUG);
    VALUE(XESS_LOGGING_LEVEL_INFO);
    VALUE(XESS_LOGGING_LEVEL_WARNING);
    VALUE(XESS_LOGGING_LEVEL_ERROR);
}

bool layouts(FILE* file, bool verify) {
    RECORD(xess_version_t, F(major); F(minor); F(patch); F(reserved););
    RECORD(xess_2d_t, F(x); F(y););
    RECORD(xess_properties_t, F(requiredDescriptorCount); F(tempBufferHeapSize); F(tempTextureHeapSize););
    RECORD(VkImageSubresourceRange, F(aspectMask); F(baseMipLevel); F(levelCount); F(baseArrayLayer); F(layerCount););
    RECORD(xess_vk_image_view_info, F(imageView); F(image); F(subresourceRange); F(format); F(width); F(height););
    RECORD(xess_d3d12_init_params_t,
        F(outputResolution); F(qualitySetting); F(initFlags); F(creationNodeMask); F(visibleNodeMask);
        F(pTempBufferHeap); F(bufferHeapOffset); F(pTempTextureHeap); F(textureHeapOffset); F(pPipelineLibrary););
    RECORD(xess_vk_init_params_t,
        F(outputResolution); F(qualitySetting); F(initFlags); F(creationNodeMask); F(visibleNodeMask);
        F(tempBufferHeap); F(bufferHeapOffset); F(tempTextureHeap); F(textureHeapOffset); F(pipelineCache););
    RECORD(xess_d3d12_execute_params_t,
        F(pColorTexture); F(pVelocityTexture); F(pDepthTexture); F(pExposureScaleTexture);
        F(pResponsivePixelMaskTexture); F(pOutputTexture); F(jitterOffsetX); F(jitterOffsetY);
        F(exposureScale); F(resetHistory); F(inputWidth); F(inputHeight); F(inputColorBase);
        F(inputMotionVectorBase); F(inputDepthBase); F(inputResponsiveMaskBase); F(reserved0);
        F(outputColorBase); F(pDescriptorHeap); F(descriptorHeapOffset););
    RECORD(xess_vk_execute_params_t,
        F(colorTexture); F(velocityTexture); F(depthTexture); F(exposureScaleTexture);
        F(responsivePixelMaskTexture); F(outputTexture); F(jitterOffsetX); F(jitterOffsetY);
        F(exposureScale); F(resetHistory); F(inputWidth); F(inputHeight); F(inputColorBase);
        F(inputMotionVectorBase); F(inputDepthBase); F(inputResponsiveMaskBase); F(reserved0);
        F(outputColorBase););
    return !verify || std::fgetc(file) == EOF;
}
#endif
