/* SPDX-License-Identifier: Apache-2.0 */
#include <windows.h>
#include <dxgi.h>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <type_traits>
#include <vector>
#include <sl_reflex.h>
#include <sl_pcl.h>
#include "sl_conversions.hpp"

#define CHECK(test) do { if (!(test)) { std::fprintf(stderr, "SL ABI failure line %d (%s)\n", __LINE__, #test); std::exit(2); } } while (0)
using R = sl::Result;
using F = sl::FrameToken;
using View = sl::ViewportHandle;
static_assert(std::is_same_v<PFun_slInit, R(const sl::Preferences&, uint64_t)>);
static_assert(std::is_same_v<PFun_slGetFeatureFunction, R(sl::Feature, const char*, void*&)>);
static_assert(std::is_same_v<PFun_slGetNewFrameToken, R(F*&, const uint32_t*)>);
static_assert(std::is_same_v<PFun_slReflexSleep, R(const F&)>);
static_assert(std::is_same_v<PFun_slPCLSetMarker, R(sl::PCLMarker, const F&)>);
static_assert(std::is_same_v<PFun_slDLSSGGetState, R(const View&, sl::DLSSGState&, const sl::DLSSGOptions*)>);
static_assert(std::is_same_v<PFun_slSetTagForFrame, R(const F&, const View&, const sl::ResourceTag*, uint32_t, sl::CommandBuffer*)>);
static_assert(std::is_same_v<PFun_slSetConstants, R(const sl::Constants&, const F&, const View&)>);
static_assert(std::is_same_v<PFun_slEvaluateFeature, R(sl::Feature, const F&, const sl::BaseStructure**, uint32_t, sl::CommandBuffer*)>);
static_assert(std::is_same_v<decltype(sl::ReflexReport::frameID), uint64_t>);
static_assert(std::is_same_v<decltype(sl::DLSSGState::lastPresentInputsProcessingCompletionFenceValue), uint64_t>);
static_assert(sizeof(sl::Boolean) == 1 && sizeof(sl::float4x4) == 64);
static_assert(std::extent_v<decltype(sl::ReflexState::frameReport)> == CSL_REPORT_COUNT);
static_assert(std::extent_v<decltype(sl::ReflexState::frameReport2)> == CSL_REPORT_COUNT);

void checkConversions() {
    const CslDlssGOptions input{1, 3, 20, 1279, 717, 3, 1280, 720, 1920, 1080, 28, 34, 40, 10, 87, 1, 1, 123.5f};
    const auto g = csl::generation(input);
    CHECK(g.structType == sl::DLSSGOptions::s_structType && g.structVersion == sl::kStructVersion5);
    CHECK(g.mode == sl::DLSSGMode::eOn && g.numFramesToGenerate == 3);
    CHECK(g.flags == (sl::DLSSGFlags::eRequestVRAMEstimate | sl::DLSSGFlags::eEnableFullscreenMenuDetection));
    CHECK(g.dynamicResWidth == 1279 && g.dynamicResHeight == 717 && g.numBackBuffers == 3);
    CHECK(g.mvecDepthWidth == 1280 && g.mvecDepthHeight == 720 && g.colorWidth == 1920 && g.colorHeight == 1080);
    CHECK(g.colorBufferFormat == 28 && g.mvecBufferFormat == 34 && g.depthBufferFormat == 40);
    CHECK(g.hudLessBufferFormat == 10 && g.uiBufferFormat == 87 && g.bReserved15 == sl::eInvalid);
    CHECK(g.enableUserInterfaceRecomposition == sl::eTrue && g.dynamicTargetFrameRate == 123.5f);
    CHECK(g.queueParallelismMode == sl::DLSSGQueueParallelismMode::eBlockNoClientQueues);

    const auto sr = csl::resolution({3, 1920, 1080, 1.25f, 0.75f, 1, 1, 0, 11, 1, 1});
    CHECK(sr.structVersion == sl::kStructVersion3 && sr.mode == sl::DLSSMode::eMaxQuality);
    CHECK(sr.outputWidth == 1920 && sr.outputHeight == 1080 && sr.qualityPreset == sl::DLSSPreset::ePresetK);
    CHECK(sr.preExposure == 1.25f && sr.exposureScale == .75f && sr.useAutoExposure && sr.alphaUpscalingEnabled);
    CHECK(sr.colorBuffersHDR && sr.indicatorInvertAxisX && !sr.indicatorInvertAxisY);
    CslConstants src{};
    for (int i = 0; i < 16; ++i) {
        src.cameraViewToClip[i] = float(i);
        src.clipToCameraView[i] = float(i + 20);
        src.clipToLensClip[i] = float(i + 40);
        src.clipToPrevClip[i] = float(i + 60);
        src.prevClipToClip[i] = float(i + 80);
    }
    src.cameraPos[2] = 999.f;
    src.cameraNear = .01f;
    src.cameraFar = 400.f;
    src.cameraFov = .75f;
    src.jitterX = -.125f;
    src.mvScaleY = .5f;
    src.reset = src.cameraMotionIncluded = src.motionVectorsJittered = 1;
    const auto c = csl::constants(src);
    CHECK(c.structVersion == sl::kStructVersion2 && c.cameraViewToClip.row[2].y == 9.f);
    CHECK(c.clipToCameraView.row[1].z == 26.f && c.clipToLensClip.row[0].w == 43.f);
    CHECK(c.clipToPrevClip.row[3].x == 72.f && c.prevClipToClip.row[2].w == 91.f);
    CHECK(c.cameraPos.z == 999.f && c.cameraNear == .01f && c.cameraFar == 400.f && c.cameraFOV == .75f);
    CHECK(c.jitterOffset.x == -.125f && c.mvecScale.y == .5f && c.reset && c.cameraMotionIncluded && c.motionVectorsJittered);
    CHECK(!c.depthInverted && !c.motionVectors3D && !c.orthographicProjection && !c.motionVectorsDilated);

    int handles[3]{};
    CslTag tag{23, 1, handles, handles + 1, handles + 2, 5, 1280, 720, 44, 2, 3, 32, 31, 7, 9, 450, 220};
    sl::Resource resource{};
    const auto actual = csl::tag(tag, resource);
    CHECK(actual.type == sl::kBufferTypeUIColorAndAlpha && actual.lifecycle == sl::eValidUntilPresent);
    CHECK(actual.resource == &resource && resource.native == handles && resource.memory == handles + 1 && resource.view == handles + 2);
    CHECK(resource.type == sl::ResourceType::eTex2d && resource.state == 5 && resource.width == 1280 && resource.height == 720);
    CHECK(resource.nativeFormat == 44 && resource.mipLevels == 2 && resource.arrayLayers == 3 && resource.flags == 32 && resource.usage == 31);
    CHECK(actual.extent.top == 7 && actual.extent.left == 9 && actual.extent.width == 450 && actual.extent.height == 220);
    tag.resource = nullptr;
    CHECK(!csl::tag(tag, resource).resource);
}

template<class T> constexpr const char* type() {
    if constexpr (std::is_same_v<T, uint32_t>) return "uint32_t";
    if constexpr (std::is_same_v<T, int32_t>) return "int32_t";
    if constexpr (std::is_same_v<T, uint64_t>) return "uint64_t";
    if constexpr (std::is_same_v<T, float>) return "float";
    if constexpr (std::is_same_v<T, float[16]>) return "float[16]";
    if constexpr (std::is_same_v<T, float[3]>) return "float[3]";
    if constexpr (std::is_same_v<T, void*>) return "void*";
    if constexpr (std::is_same_v<T, const uint16_t*>) return "uint16_t*";
    if constexpr (std::is_same_v<T, const uint32_t*>) return "uint32_t*";
    if constexpr (std::is_same_v<T, const char*>) return "char*";
    if constexpr (std::is_same_v<T, const char**>) return "char**";
    if constexpr (std::is_same_v<T, CslVersion>) return "struct_CslVersion";
    return nullptr;
}

template<class T> constexpr char carrier() {
    static_assert(std::is_pointer_v<T> || std::is_same_v<T, int32_t> || std::is_same_v<T, uint32_t>);
    return std::is_pointer_v<T> ? 'P' : 'I';
}
template<class Ret, class... Args> void signature(const char* name, Ret(*)(Args...)) {
    std::printf("FUNCTION %s %c", name, carrier<Ret>());
    (std::printf("%c", carrier<Args>()), ...);
    std::puts("");
}

int main() {
    checkConversions();
#define RECORD(T) std::printf("STRUCT " #T " %zu %zu\n", sizeof(T), alignof(T));
#define FIELD(T, f) static_assert(type<decltype(T::f)>() != nullptr); \
    std::printf("FIELD " #T " " #f " %zu %zu %zu %s\n", offsetof(T, f), sizeof(T::f), alignof(decltype(T::f)), type<decltype(T::f)>());
#define FUNCTION(name) signature(#name, static_cast<decltype(&name)>(nullptr));
#include "sl_declarations.inc"
#undef FUNCTION
#undef FIELD
#undef RECORD
#define VALUE(key, value) std::printf("VALUE " #key " %d\n", static_cast<int>(value))
    VALUE(Feature.DLSS, sl::kFeatureDLSS);
    VALUE(Feature.REFLEX, sl::kFeatureReflex);
    VALUE(Feature.PCL, sl::kFeaturePCL);
    VALUE(Feature.DLSS_G, sl::kFeatureDLSS_G);
    VALUE(ReflexMode.OFF, sl::ReflexMode::eOff);
    VALUE(ReflexMode.LOW_LATENCY, sl::ReflexMode::eLowLatency);
    VALUE(ReflexMode.BOOST, sl::ReflexMode::eLowLatencyWithBoost);
    VALUE(HotKey.PING_MESSAGE, sl::PCLHotKey::eUsePingMessage);
    VALUE(HotKey.F13, sl::PCLHotKey::eVK_F13);
    VALUE(HotKey.F14, sl::PCLHotKey::eVK_F14);
    VALUE(HotKey.F15, sl::PCLHotKey::eVK_F15);
    VALUE(Marker.SIMULATION_START, sl::PCLMarker::eSimulationStart);
    VALUE(Marker.SIMULATION_END, sl::PCLMarker::eSimulationEnd);
    VALUE(Marker.RENDER_SUBMIT_START, sl::PCLMarker::eRenderSubmitStart);
    VALUE(Marker.RENDER_SUBMIT_END, sl::PCLMarker::eRenderSubmitEnd);
    VALUE(Marker.PRESENT_START, sl::PCLMarker::ePresentStart);
    VALUE(Marker.PRESENT_END, sl::PCLMarker::ePresentEnd);
    VALUE(Marker.TRIGGER_FLASH, sl::PCLMarker::eTriggerFlash);
    VALUE(Marker.PC_LATENCY_PING, sl::PCLMarker::ePCLatencyPing);
    VALUE(Marker.OUT_OF_BAND_RENDER_SUBMIT_START, sl::PCLMarker::eOutOfBandRenderSubmitStart);
    VALUE(Marker.OUT_OF_BAND_RENDER_SUBMIT_END, sl::PCLMarker::eOutOfBandRenderSubmitEnd);
    VALUE(Marker.OUT_OF_BAND_PRESENT_START, sl::PCLMarker::eOutOfBandPresentStart);
    VALUE(Marker.OUT_OF_BAND_PRESENT_END, sl::PCLMarker::eOutOfBandPresentEnd);
    VALUE(Marker.CONTROLLER_INPUT_SAMPLE, sl::PCLMarker::eControllerInputSample);
    VALUE(Marker.DELTA_T_CALCULATION, sl::PCLMarker::eDeltaTCalculation);
    VALUE(Marker.LATE_WARP_PRESENT_START, sl::PCLMarker::eLateWarpPresentStart);
    VALUE(Marker.LATE_WARP_PRESENT_END, sl::PCLMarker::eLateWarpPresentEnd);
    VALUE(Marker.CAMERA_CONSTRUCTED, sl::PCLMarker::eCameraConstructed);
    VALUE(Marker.LATE_WARP_RENDER_SUBMIT_START, sl::PCLMarker::eLateWarpRenderSubmitStart);
    VALUE(Marker.LATE_WARP_RENDER_SUBMIT_END, sl::PCLMarker::eLateWarpRenderSubmitEnd);
    VALUE(Marker.VENDOR_INTERNAL_ASYNC_PRESENT_START, sl::PCLMarker::eVendorInternalAsyncPresentStart);
    VALUE(Marker.VENDOR_INTERNAL_ASYNC_PRESENT_END, sl::PCLMarker::eVendorInternalAsyncPresentEnd);
    VALUE(Marker.NUM_PRESENTS_IN_BATCH, sl::PCLMarker::eNumPresentsInBatch);
    VALUE(DlssGMode.OFF, sl::DLSSGMode::eOff);
    VALUE(DlssGMode.ON, sl::DLSSGMode::eOn);
    VALUE(DlssGMode.AUTO, sl::DLSSGMode::eAuto);
    VALUE(DlssGMode.DYNAMIC, sl::DLSSGMode::eDynamic);
    VALUE(QueueParallelism.BLOCK_PRESENTING_QUEUE, sl::DLSSGQueueParallelismMode::eBlockPresentingClientQueue);
    VALUE(QueueParallelism.BLOCK_NO_QUEUES, sl::DLSSGQueueParallelismMode::eBlockNoClientQueues);
    VALUE(DlssPreset.DEFAULT, sl::DLSSPreset::eDefault);
    VALUE(DlssPreset.E, sl::DLSSPreset::ePresetE);
    VALUE(DlssPreset.F, sl::DLSSPreset::ePresetF);
    VALUE(DlssPreset.G, sl::DLSSPreset::ePresetG);
    VALUE(DlssPreset.H, sl::DLSSPreset::ePresetH);
    VALUE(DlssPreset.I, sl::DLSSPreset::ePresetI);
    VALUE(DlssPreset.J, sl::DLSSPreset::ePresetJ);
    VALUE(DlssPreset.K, sl::DLSSPreset::ePresetK);
    VALUE(DlssPreset.L, sl::DLSSPreset::ePresetL);
    VALUE(DlssPreset.M, sl::DLSSPreset::ePresetM);
    VALUE(DlssPreset.N, sl::DLSSPreset::ePresetN);
    VALUE(DlssPreset.O, sl::DLSSPreset::ePresetO);
    VALUE(Buffer.DEPTH, sl::kBufferTypeDepth);
    VALUE(Buffer.MOTION_VECTORS, sl::kBufferTypeMotionVectors);
    VALUE(Buffer.HUD_LESS_COLOR, sl::kBufferTypeHUDLessColor);
    VALUE(Buffer.SCALING_INPUT_COLOR, sl::kBufferTypeScalingInputColor);
    VALUE(Buffer.SCALING_OUTPUT_COLOR, sl::kBufferTypeScalingOutputColor);
    VALUE(Buffer.EXPOSURE, sl::kBufferTypeExposure);
    VALUE(Buffer.UI_COLOR_AND_ALPHA, sl::kBufferTypeUIColorAndAlpha);
    VALUE(Buffer.BIAS_CURRENT_COLOR, sl::kBufferTypeBiasCurrentColorHint);
    VALUE(Lifecycle.NOW, sl::eOnlyValidNow);
    VALUE(Lifecycle.UNTIL_PRESENT, sl::eValidUntilPresent);
    VALUE(Lifecycle.UNTIL_EVALUATE, sl::eValidUntilEvaluate);
    VALUE(DlssGFlags.SHOW_ONLY_INTERPOLATED_FRAME, sl::DLSSGFlags::eShowOnlyInterpolatedFrame);
    VALUE(DlssGFlags.DYNAMIC_RESOLUTION_ENABLED, sl::DLSSGFlags::eDynamicResolutionEnabled);
    VALUE(DlssGFlags.REQUEST_VRAM_ESTIMATE, sl::DLSSGFlags::eRequestVRAMEstimate);
    VALUE(DlssGFlags.RETAIN_RESOURCES_WHEN_OFF, sl::DLSSGFlags::eRetainResourcesWhenOff);
    VALUE(DlssGFlags.ENABLE_FULLSCREEN_MENU_DETECTION, sl::DLSSGFlags::eEnableFullscreenMenuDetection);
    VALUE(DlssGStatus.OK, sl::DLSSGStatus::eOk);
    VALUE(DlssGStatus.RESOLUTION_TOO_LOW, sl::DLSSGStatus::eFailResolutionTooLow);
    VALUE(DlssGStatus.REFLEX_NOT_DETECTED, sl::DLSSGStatus::eFailReflexNotDetectedAtRuntime);
    VALUE(DlssGStatus.HDR_FORMAT_NOT_SUPPORTED, sl::DLSSGStatus::eFailHDRFormatNotSupported);
    VALUE(DlssGStatus.COMMON_CONSTANTS_INVALID, sl::DLSSGStatus::eFailCommonConstantsInvalid);
    VALUE(DlssGStatus.BACK_BUFFER_INDEX_NOT_QUERIED, sl::DLSSGStatus::eFailGetCurrentBackBufferIndexNotCalled);
    VALUE(Quality.OFF, sl::DLSSMode::eOff);
    VALUE(Quality.PERFORMANCE, sl::DLSSMode::eMaxPerformance);
    VALUE(Quality.BALANCED, sl::DLSSMode::eBalanced);
    VALUE(Quality.QUALITY, sl::DLSSMode::eMaxQuality);
    VALUE(Quality.ULTRA_PERFORMANCE, sl::DLSSMode::eUltraPerformance);
    VALUE(Quality.ULTRA_QUALITY, sl::DLSSMode::eUltraQuality);
    VALUE(Quality.DLAA, sl::DLSSMode::eDLAA);
    VALUE(Code.INVALID_ARGUMENT, CSL_INVALID);
    VALUE(Code.WRONG_OWNER, CSL_OWNER);
    VALUE(Code.DLL, CSL_DLL);
    VALUE(Code.SIGNATURE, CSL_SIGNATURE);
    VALUE(Code.SYMBOL, CSL_SYMBOL);
    VALUE(Code.EXCEPTION, CSL_EXCEPTION);
    VALUE(Code.COM, CSL_COM);
    VALUE(Code.TOKEN, CSL_TOKEN);
    VALUE(Code.OK, sl::Result::eOk);
    VALUE(Code.IO, sl::Result::eErrorIO);
    VALUE(Code.DRIVER_OUT_OF_DATE, sl::Result::eErrorDriverOutOfDate);
    VALUE(Code.OS_OUT_OF_DATE, sl::Result::eErrorOSOutOfDate);
    VALUE(Code.OS_DISABLED_HWS, sl::Result::eErrorOSDisabledHWS);
    VALUE(Code.DEVICE_NOT_CREATED, sl::Result::eErrorDeviceNotCreated);
    VALUE(Code.NO_SUPPORTED_ADAPTER_FOUND, sl::Result::eErrorNoSupportedAdapterFound);
    VALUE(Code.ADAPTER_NOT_SUPPORTED, sl::Result::eErrorAdapterNotSupported);
    VALUE(Code.NO_PLUGINS, sl::Result::eErrorNoPlugins);
    VALUE(Code.VULKAN_API, sl::Result::eErrorVulkanAPI);
    VALUE(Code.DXGI_API, sl::Result::eErrorDXGIAPI);
    VALUE(Code.D3D_API, sl::Result::eErrorD3DAPI);
    VALUE(Code.NRD_API, sl::Result::eErrorNRDAPI);
    VALUE(Code.NVAPI, sl::Result::eErrorNVAPI);
    VALUE(Code.REFLEX_API, sl::Result::eErrorReflexAPI);
    VALUE(Code.NGX_FAILED, sl::Result::eErrorNGXFailed);
    VALUE(Code.JSON_PARSING, sl::Result::eErrorJSONParsing);
    VALUE(Code.MISSING_PROXY, sl::Result::eErrorMissingProxy);
    VALUE(Code.MISSING_RESOURCE_STATE, sl::Result::eErrorMissingResourceState);
    VALUE(Code.INVALID_INTEGRATION, sl::Result::eErrorInvalidIntegration);
    VALUE(Code.MISSING_INPUT_PARAMETER, sl::Result::eErrorMissingInputParameter);
    VALUE(Code.NOT_INITIALIZED, sl::Result::eErrorNotInitialized);
    VALUE(Code.COMPUTE_FAILED, sl::Result::eErrorComputeFailed);
    VALUE(Code.INIT_NOT_CALLED, sl::Result::eErrorInitNotCalled);
    VALUE(Code.EXCEPTION_HANDLER, sl::Result::eErrorExceptionHandler);
    VALUE(Code.INVALID_PARAMETER, sl::Result::eErrorInvalidParameter);
    VALUE(Code.MISSING_CONSTANTS, sl::Result::eErrorMissingConstants);
    VALUE(Code.DUPLICATED_CONSTANTS, sl::Result::eErrorDuplicatedConstants);
    VALUE(Code.MISSING_OR_INVALID_API, sl::Result::eErrorMissingOrInvalidAPI);
    VALUE(Code.COMMON_CONSTANTS_MISSING, sl::Result::eErrorCommonConstantsMissing);
    VALUE(Code.UNSUPPORTED_INTERFACE, sl::Result::eErrorUnsupportedInterface);
    VALUE(Code.FEATURE_MISSING, sl::Result::eErrorFeatureMissing);
    VALUE(Code.FEATURE_NOT_SUPPORTED, sl::Result::eErrorFeatureNotSupported);
    VALUE(Code.FEATURE_MISSING_HOOKS, sl::Result::eErrorFeatureMissingHooks);
    VALUE(Code.FEATURE_FAILED_TO_LOAD, sl::Result::eErrorFeatureFailedToLoad);
    VALUE(Code.FEATURE_WRONG_PRIORITY, sl::Result::eErrorFeatureWrongPriority);
    VALUE(Code.FEATURE_MISSING_DEPENDENCY, sl::Result::eErrorFeatureMissingDependency);
    VALUE(Code.FEATURE_MANAGER_INVALID_STATE, sl::Result::eErrorFeatureManagerInvalidState);
    VALUE(Code.INVALID_STATE, sl::Result::eErrorInvalidState);
    VALUE(Code.WARN_OUT_OF_VRAM, sl::Result::eWarnOutOfVRAM);
    VALUE(ReportCount, sl::kReflexFrameReportCount);
    VALUE(SdkVersion, (SL_VERSION_MAJOR << 16) | (SL_VERSION_MINOR << 8) | SL_VERSION_PATCH);
    return 0;
}
