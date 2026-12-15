/*
 * AMD FSR SDK 2.4.0, Copyright (C) 2026 Advanced Micro Devices, Inc. MIT.
 * Embedded Vulkan declarations, Copyright 2015-2026 The Khronos Group Inc. MIT.
 * See LICENSE-AMD.txt, LICENSE-VULKAN.txt and tools/normalize_fg.py.
 * Parsed after caelum_fsr.h. Cross-API PFNs use their native FFM descriptors.
 */
struct FfxVkExtent2D {
    uint32_t width;
    uint32_t height;
};

struct FfxVkSwapchainCreateInfoKHR {
    int32_t sType;
    const void* pNext;
    uint32_t flags;
    void* /* VkSurfaceKHR */ surface;
    uint32_t minImageCount;
    int32_t imageFormat;
    int32_t imageColorSpace;
    struct FfxVkExtent2D imageExtent;
    uint32_t imageArrayLayers;
    uint32_t imageUsage;
    int32_t imageSharingMode;
    uint32_t queueFamilyIndexCount;
    const uint32_t* pQueueFamilyIndices;
    int32_t preTransform;
    int32_t compositeAlpha;
    int32_t presentMode;
    uint32_t clipped;
    void* /* VkSwapchainKHR */ oldSwapchain;
};

struct FfxApiRect2D {
    int32_t left;
    int32_t top;
    int32_t width;
    int32_t height;
};

enum FfxApiBackbufferTransferFunction {
    FFX_API_BACKBUFFER_TRANSFER_FUNCTION_SRGB = 0,
    FFX_API_BACKBUFFER_TRANSFER_FUNCTION_PQ = 1,
    FFX_API_BACKBUFFER_TRANSFER_FUNCTION_SCRGB = 2,
};

struct VkQueueInfoFFXAPI {
    void* /* VkQueue */ queue;
    uint32_t familyIndex;
    void* /* PFN_vkQueueSubmitFFXAPI */ submitFunc;
};

struct FfxApiSwapchainFramePacingTuning {
    float safetyMarginInMs;
    float varianceFactor;
    uint8_t allowHybridSpin;
    uint32_t hybridSpinTime;
    uint8_t allowWaitForSingleObjectOnFence;
};

enum FfxApiCreateContextFramegenerationFlags {
    FFX_FRAMEGENERATION_ENABLE_ASYNC_WORKLOAD_SUPPORT = 1,
    FFX_FRAMEGENERATION_ENABLE_DISPLAY_RESOLUTION_MOTION_VECTORS = 2,
    FFX_FRAMEGENERATION_ENABLE_MOTION_VECTORS_JITTER_CANCELLATION = 4,
    FFX_FRAMEGENERATION_ENABLE_DEPTH_INVERTED = 8,
    FFX_FRAMEGENERATION_ENABLE_DEPTH_INFINITE = 16,
    FFX_FRAMEGENERATION_ENABLE_HIGH_DYNAMIC_RANGE = 32,
    FFX_FRAMEGENERATION_ENABLE_DEBUG_CHECKING = 64,
};

enum FfxApiDispatchFramegenerationFlags {
    FFX_FRAMEGENERATION_FLAG_DRAW_DEBUG_TEAR_LINES = 1,
    FFX_FRAMEGENERATION_FLAG_DRAW_DEBUG_RESET_INDICATORS = 2,
    FFX_FRAMEGENERATION_FLAG_DRAW_DEBUG_VIEW = 4,
    FFX_FRAMEGENERATION_FLAG_NO_SWAPCHAIN_CONTEXT_NOTIFY = 8,
    FFX_FRAMEGENERATION_FLAG_DRAW_DEBUG_PACING_LINES = 16,
    FFX_FRAMEGENERATION_FLAG_RESERVED_1 = 32,
    FFX_FRAMEGENERATION_FLAG_RESERVED_2 = 64,
};

enum FfxApiUiCompositionFlags {
    FFX_FRAMEGENERATION_UI_COMPOSITION_FLAG_USE_PREMUL_ALPHA = 1,
    FFX_FRAMEGENERATION_UI_COMPOSITION_FLAG_ENABLE_INTERNAL_UI_DOUBLE_BUFFERING = 2,
};

struct ffxCreateContextDescFrameGeneration {
    struct ffxApiHeader header;
    uint32_t flags;
    struct FfxApiDimensions2D displaySize;
    struct FfxApiDimensions2D maxRenderSize;
    uint32_t backBufferFormat;
};

struct ffxCallbackDescFrameGenerationPresent {
    struct ffxApiHeader header;
    void* device;
    void* commandList;
    struct FfxApiResource currentBackBuffer;
    struct FfxApiResource currentUI;
    struct FfxApiResource outputSwapChainBuffer;
    uint8_t isGeneratedFrame;
    uint64_t frameID;
};

struct ffxDispatchDescFrameGeneration {
    struct ffxApiHeader header;
    void* commandList;
    struct FfxApiResource presentColor;
    struct FfxApiResource outputs[4];
    uint32_t numGeneratedFrames;
    uint8_t reset;
    uint32_t backbufferTransferFunction;
    float minMaxLuminance[2];
    struct FfxApiRect2D generationRect;
    uint64_t frameID;
};

struct ffxConfigureDescFrameGeneration {
    struct ffxApiHeader header;
    void* swapChain;
    void* /* FfxApiPresentCallbackFunc */ presentCallback;
    void* presentCallbackUserContext;
    void* /* FfxApiFrameGenerationDispatchFunc */ frameGenerationCallback;
    void* frameGenerationCallbackUserContext;
    uint8_t frameGenerationEnabled;
    uint8_t allowAsyncWorkloads;
    struct FfxApiResource HUDLessColor;
    uint32_t flags;
    uint8_t onlyPresentGenerated;
    struct FfxApiRect2D generationRect;
    uint64_t frameID;
};

struct ffxDispatchDescFrameGenerationPrepare {
    struct ffxApiHeader header;
    uint64_t frameID;
    uint32_t flags;
    void* commandList;
    struct FfxApiDimensions2D renderSize;
    struct FfxApiFloatCoords2D jitterOffset;
    struct FfxApiFloatCoords2D motionVectorScale;
    float frameTimeDelta;
    uint8_t unused_reset;
    float cameraNear;
    float cameraFar;
    float cameraFovAngleVertical;
    float viewSpaceToMetersFactor;
    struct FfxApiResource depth;
    struct FfxApiResource motionVectors;
};

struct ffxConfigureDescFrameGenerationKeyValue {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t u64;
    void* ptr;
};

enum FfxApiConfigureFrameGenerationKey {
    FFX_API_CONFIGURE_FRAMEGENERATION_KEY_DEBUG_VIEW_MODE = 0,
    FFX_API_CONFIGURE_FRAMEGENERATION_KEY_DEBUG_VIEW_FLOW_SCALE = 1,
};

struct ffxQueryDescFrameGenerationGetGPUMemoryUsage {
    struct ffxApiHeader header;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGeneration;
};

struct ffxConfigureDescFrameGenerationRegisterDistortionFieldResource {
    struct ffxApiHeader header;
    struct FfxApiResource distortionField;
};

struct ffxCreateContextDescFrameGenerationHudless {
    struct ffxApiHeader header;
    uint32_t hudlessBackBufferFormat;
};

struct ffxDispatchDescFrameGenerationPrepareCameraInfo {
    struct ffxApiHeader header;
    float cameraPosition[3];
    float cameraUp[3];
    float cameraRight[3];
    float cameraForward[3];
};

struct ffxQueryDescFrameGenerationGetGPUMemoryUsageV2 {
    struct ffxApiHeader header;
    void* device;
    struct FfxApiDimensions2D maxRenderSize;
    struct FfxApiDimensions2D displaySize;
    uint32_t createFlags;
    uint32_t dispatchFlags;
    uint32_t backBufferFormat;
    uint32_t hudlessBackBufferFormat;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGeneration;
};

struct ffxDispatchDescFrameGenerationPrepareV2 {
    struct ffxApiHeader header;
    uint64_t frameID;
    uint32_t flags;
    void* commandList;
    struct FfxApiDimensions2D renderSize;
    struct FfxApiFloatCoords2D jitterOffset;
    struct FfxApiFloatCoords2D motionVectorScale;
    float frameTimeDelta;
    uint8_t reset;
    float cameraNear;
    float cameraFar;
    float cameraFovAngleVertical;
    float viewSpaceToMetersFactor;
    struct FfxApiResource depth;
    struct FfxApiResource motionVectors;
    float cameraPosition[3];
    float cameraUp[3];
    float cameraRight[3];
    float cameraForward[3];
};

struct ffxCallbackDescFrameGenerationPresentPremulAlpha {
    struct ffxApiHeader header;
    uint8_t usePremulAlpha;
};

struct ffxCreateContextDescFrameGenerationVersion {
    struct ffxApiHeader header;
    uint32_t version;
};

struct FfxFrameGenerationConfig {
    struct ffxApiHeader header;
    void* swapChain;
    void* /* FfxApiPresentCallbackFunc */ presentCallback;
    void* presentCallbackContext;
    void* /* FfxApiFrameGenerationDispatchFunc */ frameGenerationCallback;
    void* frameGenerationCallbackContext;
    uint8_t frameGenerationEnabled;
    uint8_t allowAsyncWorkloads;
    uint8_t allowAsyncPresent;
    struct FfxApiResource HUDLessColor;
    uint32_t flags;
    uint8_t onlyPresentInterpolated;
    struct FfxApiRect2D interpolationRect;
    uint64_t frameID;
    uint8_t drawDebugPacingLines;
};

struct ffxCreateContextDescFrameGenerationSwapChainWrapDX12 {
    struct ffxApiHeader header;
    void* /* IDXGISwapChain4* */* swapchain;
    void* /* ID3D12CommandQueue* */ gameQueue;
};

struct ffxCreateContextDescFrameGenerationSwapChainNewDX12 {
    struct ffxApiHeader header;
    void* /* IDXGISwapChain4* */* swapchain;
    void* /* DXGI_SWAP_CHAIN_DESC* */ desc;
    void* /* IDXGIFactory* */ dxgiFactory;
    void* /* ID3D12CommandQueue* */ gameQueue;
};

struct ffxCreateContextDescFrameGenerationSwapChainForHwndDX12 {
    struct ffxApiHeader header;
    void* /* IDXGISwapChain4* */* swapchain;
    void* /* HWND */ hwnd;
    void* /* DXGI_SWAP_CHAIN_DESC1* */ desc;
    void* /* DXGI_SWAP_CHAIN_FULLSCREEN_DESC* */ fullscreenDesc;
    void* /* IDXGIFactory* */ dxgiFactory;
    void* /* ID3D12CommandQueue* */ gameQueue;
};

struct ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceDX12 {
    struct ffxApiHeader header;
    struct FfxApiResource uiResource;
    uint32_t flags;
};

struct ffxQueryDescFrameGenerationSwapChainInterpolationCommandListDX12 {
    struct ffxApiHeader header;
    void** pOutCommandList;
};

struct ffxQueryDescFrameGenerationSwapChainInterpolationTextureDX12 {
    struct ffxApiHeader header;
    struct FfxApiResource* pOutTexture;
};

struct ffxDispatchDescFrameGenerationSwapChainWaitForPresentsDX12 {
    struct ffxApiHeader header;
};

struct ffxConfigureDescFrameGenerationSwapChainKeyValueDX12 {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t u64;
    void* ptr;
};

enum FfxApiConfigureFrameGenerationSwapChainKeyDX12 {
    FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK = 0,
    FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING = 2,
};

struct ffxQueryFrameGenerationSwapChainGetGPUMemoryUsageDX12 {
    struct ffxApiHeader header;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGenerationSwapchain;
};

struct ffxQueryFrameGenerationSwapChainGetGPUMemoryUsageDX12V2 {
    struct ffxApiHeader header;
    void* device;
    struct FfxApiDimensions2D displaySize;
    uint32_t backBufferFormat;
    uint32_t backBufferCount;
    struct FfxApiDimensions2D uiResourceSize;
    uint32_t uiResourceFormat;
    uint32_t flags;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGenerationSwapchain;
};

struct ffxCreateContextDescFrameGenerationSwapChainVersionDX12 {
    struct ffxApiHeader header;
    uint32_t version;
};

struct ffxCreateContextDescFrameGenerationSwapChainVK {
    struct ffxApiHeader header;
    void* /* VkPhysicalDevice */ physicalDevice;
    void* /* VkDevice */ device;
    void* /* VkSwapchainKHR */* swapchain;
    void* /* VkAllocationCallbacks* */ allocator;
    struct FfxVkSwapchainCreateInfoKHR createInfo;
    struct VkQueueInfoFFXAPI gameQueue;
    struct VkQueueInfoFFXAPI asyncComputeQueue;
    struct VkQueueInfoFFXAPI presentQueue;
    struct VkQueueInfoFFXAPI imageAcquireQueue;
};

struct ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceVK {
    struct ffxApiHeader header;
    struct FfxApiResource uiResource;
    uint32_t flags;
};

struct ffxQueryDescFrameGenerationSwapChainInterpolationCommandListVK {
    struct ffxApiHeader header;
    void** pOutCommandList;
};

struct ffxQueryDescFrameGenerationSwapChainInterpolationTextureVK {
    struct ffxApiHeader header;
    struct FfxApiResource* pOutTexture;
};

struct ffxDispatchDescFrameGenerationSwapChainWaitForPresentsVK {
    struct ffxApiHeader header;
};

struct ffxConfigureDescFrameGenerationSwapChainKeyValueVK {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t u64;
    void* ptr;
};

enum FfxApiConfigureFrameGenerationSwapChainKeyVK {
    FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK = 0,
    FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING = 2,
};

struct ffxQueryFrameGenerationSwapChainGetGPUMemoryUsageVK {
    struct ffxApiHeader header;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGenerationSwapchain;
};

struct ffxQueryFrameGenerationSwapChainGetGPUMemoryUsageVKV2 {
    struct ffxApiHeader header;
    void* /* VkDevice */ device;
    void* /* VkPhysicalDevice */ physicalDevice;
    struct FfxApiDimensions2D displaySize;
    uint32_t backBufferFormat;
    uint32_t backBufferCount;
    struct FfxApiDimensions2D uiResourceSize;
    uint32_t uiResourceFormat;
    uint32_t flags;
    uint32_t composeOnGameQueue;
    uint32_t reserved;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageFrameGenerationSwapchain;
};

struct ffxQueryDescSwapchainReplacementFunctionsVK {
    struct ffxApiHeader header;
    void* /* PFN_vkCreateSwapchainFFXAPI */ pOutCreateSwapchainFFXAPI;
    void* /* PFN_vkDestroySwapchainFFXAPI */ pOutDestroySwapchainFFXAPI;
    void* /* PFN_vkGetSwapchainImagesKHR */ pOutGetSwapchainImagesKHR;
    void* /* PFN_vkAcquireNextImageKHR */ pOutAcquireNextImageKHR;
    void* /* PFN_vkQueuePresentKHR */ pOutQueuePresentKHR;
    void* /* PFN_vkSetHdrMetadataEXT */ pOutSetHdrMetadataEXT;
    void* /* PFN_getLastPresentCountFFXAPI */ pOutGetLastPresentCountFFXAPI;
};

struct ffxCreateContextDescFrameGenerationSwapChainModeVK {
    struct ffxApiHeader header;
    uint8_t composeOnPresentQueue;
};

struct ffxCreateContextDescFrameGenerationSwapChainVersionVK {
    struct ffxApiHeader header;
    uint32_t version;
};
