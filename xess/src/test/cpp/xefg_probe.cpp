#define NOMINMAX
#include <windows.h>
#include <xess_fg/xefg_swapchain.h>
#include <xess_fg/xefg_swapchain_d3d12.h>

#ifndef CAELUM_XESS_AST
using ProbeResult = xefg_swapchain_result_t;
using Version = xefg_swapchain_version_t;
using VersionFunction = decltype(&xefgSwapChainGetVersion);
constexpr auto versionSymbol = "xefgSwapChainGetVersion";

ProbeResult enumSample(ProbeResult, bool reverse) {
    return reverse ? XEFG_SWAPCHAIN_RESULT_ERROR_MISMATCH_INPUT_RESOURCES : XEFG_SWAPCHAIN_RESULT_WARNING_TOO_FEW_FRAMES;
}
xefg_swapchain_ui_mode_t enumSample(xefg_swapchain_ui_mode_t, bool reverse) {
    return reverse ? XEFG_SWAPCHAIN_UI_MODE_HUDLESS_UITEXTURE : XEFG_SWAPCHAIN_UI_MODE_BACKBUFFER_HUDLESS;
}
xefg_swapchain_resource_type_t enumSample(xefg_swapchain_resource_type_t, bool reverse) {
    return reverse ? XEFG_SWAPCHAIN_RES_MOTION_VECTOR : XEFG_SWAPCHAIN_RES_UI;
}
xefg_swapchain_resource_validity_t enumSample(xefg_swapchain_resource_validity_t, bool reverse) {
    return reverse ? XEFG_SWAPCHAIN_RV_ONLY_NOW : XEFG_SWAPCHAIN_RV_UNTIL_NEXT_PRESENT;
}
D3D12_RESOURCE_STATES enumSample(D3D12_RESOURCE_STATES, bool reverse) {
    return reverse ? D3D12_RESOURCE_STATE_COPY_SOURCE : D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE;
}

#include "abi_common.hpp"
static_assert(std::is_same_v<xefg_swapchain_app_log_callback_t, void (*)(const char*, xefg_swapchain_logging_level_t, void*)>);
static_assert(XEFG_SWAPCHAIN_USE_MAX_SUPPORTED_INTERPOLATED_FRAMES == UINT32_MAX);
static_assert(sizeof(DXGI_FORMAT) == 4);

template<class T>
constexpr const char* fieldType() {
#define TYPE(TY) if constexpr (std::is_same_v<T, TY>) return #TY
    TYPE(uint16_t);
    TYPE(uint32_t);
    TYPE(uint64_t);
    TYPE(float);
    TYPE(float[16]);
    TYPE(xefg_swapchain_2d_t);
    TYPE(xefg_swapchain_result_t);
    TYPE(xefg_swapchain_ui_mode_t);
    TYPE(xefg_swapchain_resource_type_t);
    TYPE(xefg_swapchain_resource_validity_t);
    TYPE(D3D12_RESOURCE_STATES);
    TYPE(IDXGISwapChain*);
    TYPE(ID3D12Heap*);
    TYPE(ID3D12PipelineLibrary*);
    TYPE(ID3D12Resource*);
#undef TYPE
    return nullptr;
}

void symbols() {
    using Context = xefg_swapchain_handle_t;
    using Init = xefg_swapchain_d3d12_init_params_t;
    SYMBOL(xefgSwapChainGetVersion, Version*);
    SYMBOL(xefgSwapChainGetProperties, Context, xefg_swapchain_properties_t*);
    SYMBOL(xefgSwapChainTagFrameConstants, Context, uint32_t, const xefg_swapchain_frame_constant_data_t*);
    SYMBOL(xefgSwapChainSetEnabled, Context, uint32_t);
    SYMBOL(xefgSwapChainSetPresentId, Context, uint32_t);
    SYMBOL(xefgSwapChainGetLastPresentStatus, Context, xefg_swapchain_present_status_t*);
    SYMBOL(xefgSwapChainSetLoggingCallback, Context, xefg_swapchain_logging_level_t, xefg_swapchain_app_log_callback_t, void*);
    SYMBOL(xefgSwapChainDestroy, Context);
    SYMBOL(xefgSwapChainSetLatencyReduction, Context, void*);
    SYMBOL(xefgSwapChainSetSceneChangeThreshold, Context, float);
    SYMBOL(xefgSwapChainGetPipelineBuildStatus, Context);
    SYMBOL(xefgSwapChainSetNumInterpolatedFrames, Context, uint32_t);
    SYMBOL(xefgSwapChainSetUiCompositionState, Context, xefg_swapchain_ui_composition_state_t);
    SYMBOL(xefgSwapChainD3D12CreateContext, ID3D12Device*, Context*);
    SYMBOL(xefgSwapChainD3D12BuildPipelines, Context, ID3D12PipelineLibrary*, uint8_t, uint32_t);
    SYMBOL(xefgSwapChainD3D12GetProperties, Context, const Init*, uint32_t, uint32_t, DXGI_FORMAT, xefg_swapchain_properties_t*);
    SYMBOL(xefgSwapChainD3D12InitFromSwapChain, Context, ID3D12CommandQueue*, const Init*);
    SYMBOL(xefgSwapChainD3D12InitFromSwapChainDesc, Context, HWND, const DXGI_SWAP_CHAIN_DESC1*,
        const DXGI_SWAP_CHAIN_FULLSCREEN_DESC*, ID3D12CommandQueue*, IDXGIFactory2*, const Init*);
    SYMBOL(xefgSwapChainD3D12GetSwapChainPtr, Context, REFIID, void**);
    SYMBOL(xefgSwapChainD3D12TagFrameResource, Context, ID3D12CommandList*, uint32_t, const xefg_swapchain_d3d12_resource_data_t*);
    SYMBOL(xefgSwapChainD3D12SetDescriptorHeap, Context, ID3D12DescriptorHeap*, uint32_t);
    SYMBOL(xefgSwapChainD3D12UpdateExternalHeapOnResize, Context, ID3D12Heap*, uint64_t, ID3D12Heap*, uint64_t);
    SYMBOL(xefgSwapChainD3D12GetInitializationParameters, Context, Init*);
}

void constants() {
    ENUM(xefg_swapchain_resource_validity_t);
    ENUM(xefg_swapchain_init_flags_t);
    ENUM(xefg_swapchain_resource_type_t);
    ENUM(xefg_swapchain_result_t);
    ENUM(xefg_swapchain_logging_level_t);
    ENUM(xefg_swapchain_ui_mode_t);
    ENUM(xefg_swapchain_ui_composition_state_t);
    ENUM(D3D12_RESOURCE_STATES);
    VALUE(XEFG_SWAPCHAIN_RV_UNTIL_NEXT_PRESENT);
    VALUE(XEFG_SWAPCHAIN_RV_ONLY_NOW);
    VALUE(XEFG_SWAPCHAIN_RV_COUNT);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_NONE);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_INVERTED_DEPTH);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_EXTERNAL_DESCRIPTOR_HEAP);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_HIGH_RES_MV);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_USE_NDC_VELOCITY);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_JITTERED_MV);
    VALUE(XEFG_SWAPCHAIN_INIT_FLAG_UITEXTURE_NOT_PREMUL_ALPHA);
    VALUE(XEFG_SWAPCHAIN_RES_HUDLESS_COLOR);
    VALUE(XEFG_SWAPCHAIN_RES_DEPTH);
    VALUE(XEFG_SWAPCHAIN_RES_MOTION_VECTOR);
    VALUE(XEFG_SWAPCHAIN_RES_UI);
    VALUE(XEFG_SWAPCHAIN_RES_BACKBUFFER);
    VALUE(XEFG_SWAPCHAIN_RES_COUNT);
    VALUE(XEFG_SWAPCHAIN_RESULT_WARNING_OLD_DRIVER);
    VALUE(XEFG_SWAPCHAIN_RESULT_WARNING_TOO_FEW_FRAMES);
    VALUE(XEFG_SWAPCHAIN_RESULT_WARNING_FRAMES_ID_MISMATCH);
    VALUE(XEFG_SWAPCHAIN_RESULT_WARNING_MISSING_PRESENT_STATUS);
    VALUE(XEFG_SWAPCHAIN_RESULT_WARNING_RESOURCE_SIZES_MISMATCH);
    VALUE(XEFG_SWAPCHAIN_RESULT_SUCCESS);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED_DEVICE);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED_DRIVER);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_UNINITIALIZED);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_ARGUMENT);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_DEVICE_OUT_OF_MEMORY);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_DEVICE);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_NOT_IMPLEMENTED);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_CONTEXT);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_OPERATION_IN_PROGRESS);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_CANT_LOAD_LIBRARY);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_MISMATCH_INPUT_RESOURCES);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_INCORRECT_OUTPUT_RESOURCES);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_INCORRECT_INPUT_RESOURCES);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_LATENCY_REDUCTION_UNSUPPORTED);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_LATENCY_REDUCTION_FUNCTION_MISSING);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_HRESULT_FAILURE);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_DXGI_INVALID_CALL);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_POINTER_STILL_IN_USE);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_DESCRIPTOR_HEAP);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_WRONG_CALL_ORDER);
    VALUE(XEFG_SWAPCHAIN_RESULT_ERROR_UNKNOWN);
    VALUE(XEFG_SWAPCHAIN_LOGGING_LEVEL_DEBUG);
    VALUE(XEFG_SWAPCHAIN_LOGGING_LEVEL_INFO);
    VALUE(XEFG_SWAPCHAIN_LOGGING_LEVEL_WARNING);
    VALUE(XEFG_SWAPCHAIN_LOGGING_LEVEL_ERROR);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_AUTO);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_NONE);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_BACKBUFFER_UITEXTURE);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_HUDLESS_UITEXTURE);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_BACKBUFFER_HUDLESS);
    VALUE(XEFG_SWAPCHAIN_UI_MODE_BACKBUFFER_HUDLESS_UITEXTURE);
    VALUE(XEFG_SWAPCHAIN_UI_COMPOSITION_STATE_DISABLED);
    VALUE(XEFG_SWAPCHAIN_UI_COMPOSITION_STATE_ENABLED);
}

bool layouts(FILE* file, bool verify) {
    RECORD(xefg_swapchain_version_t, F(major); F(minor); F(patch); F(reserved););
    RECORD(xefg_swapchain_2d_t, F(x); F(y););
    RECORD(xefg_swapchain_frame_constant_data_t,
        F(viewMatrix); F(projectionMatrix); F(jitterOffsetX); F(jitterOffsetY);
        F(motionVectorScaleX); F(motionVectorScaleY); F(resetHistory); F(frameRenderTime););
    RECORD(xefg_swapchain_properties_t,
        F(requiredDescriptorCount); F(tempBufferHeapSize); F(tempTextureHeapSize);
        F(constantBufferSize); F(maxSupportedInterpolations););
    RECORD(xefg_swapchain_present_status_t, F(framesPresented); F(frameGenResult); F(isFrameGenEnabled););
    RECORD(xefg_swapchain_d3d12_init_params_t,
        F(pApplicationSwapChain); F(initFlags); F(maxInterpolatedFrames); F(creationNodeMask); F(visibleNodeMask);
        F(pTempBufferHeap); F(bufferHeapOffset); F(pTempTextureHeap); F(textureHeapOffset); F(pPipelineLibrary); F(uiMode););
    RECORD(xefg_swapchain_d3d12_resource_data_t,
        F(type); F(validity); F(resourceBase); F(resourceSize); F(pResource); F(incomingState););
    return !verify || std::fgetc(file) == EOF;
}
#endif
