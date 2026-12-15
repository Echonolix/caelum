/*
 * MIT, Copyright (C) 2026 Advanced Micro Devices, Inc. See LICENSE-AMD.txt.
 * SR declarations extracted by tools/normalize.py. DLL calls and callbacks use
 * ADDRESS in FsrFunctions.kt. No global class-loader symbol resolution.
 */
#include <stdint.h>

enum FfxApiReturnCodes {
    FFX_API_RETURN_OK = 0,
    FFX_API_RETURN_ERROR = 1,
    FFX_API_RETURN_ERROR_UNKNOWN_DESCTYPE = 2,
    FFX_API_RETURN_ERROR_RUNTIME_ERROR = 3,
    FFX_API_RETURN_NO_PROVIDER = 4,
    FFX_API_RETURN_ERROR_MEMORY = 5,
    FFX_API_RETURN_ERROR_PARAMETER = 6,
    FFX_API_RETURN_PROVIDER_NO_SUPPORT_NEW_DESCTYPE = 7,
};

struct ffxApiHeader {
    uint64_t type;
    struct ffxApiHeader* pNext;
};

enum FfxApiMsgType {
    FFX_API_MESSAGE_TYPE_ERROR = 0,
    FFX_API_MESSAGE_TYPE_WARNING = 1,
    FFX_API_MESSAGE_TYPE_COUNT = 2,
};

struct ffxConfigureDescGlobalDebug {
    struct ffxApiHeader header;
    uint64_t effectId;
    void* /* ffxApiMessage */ fpMessage;
    uint32_t debugLevel;
};

struct ffxQueryDescGetVersions {
    struct ffxApiHeader header;
    uint64_t createDescType;
    void* device;
    uint64_t *outputCount;
    uint64_t *versionIds;
    const char** versionNames;
};

struct ffxOverrideVersion {
    struct ffxApiHeader header;
    uint64_t versionId;
};

struct ffxQueryGetProviderVersion {
    struct ffxApiHeader header;
    uint64_t versionId;
    const char* versionName;
};

struct ffxAllocationCallbacks {
    void* pUserData;
    void* /* ffxAlloc */ alloc;
    void* /* ffxDealloc */ dealloc;
};

struct ffxConfigureDescGlobalDebug1 {
    struct ffxApiHeader header;
    void* /* ffxApiMessage */ fpMessage;
    uint32_t debugLevel;
};

enum FfxApiSurfaceFormat {
    FFX_API_SURFACE_FORMAT_UNKNOWN = 0,
    FFX_API_SURFACE_FORMAT_R32G32B32A32_TYPELESS = 1,
    FFX_API_SURFACE_FORMAT_R32G32B32A32_UINT = 2,
    FFX_API_SURFACE_FORMAT_R32G32B32A32_FLOAT = 3,
    FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT = 4,
    FFX_API_SURFACE_FORMAT_R32G32B32_FLOAT = 5,
    FFX_API_SURFACE_FORMAT_R32G32_FLOAT = 6,
    FFX_API_SURFACE_FORMAT_R8_UINT = 7,
    FFX_API_SURFACE_FORMAT_R32_UINT = 8,
    FFX_API_SURFACE_FORMAT_R8G8B8A8_TYPELESS = 9,
    FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM = 10,
    FFX_API_SURFACE_FORMAT_R8G8B8A8_SNORM = 11,
    FFX_API_SURFACE_FORMAT_R8G8B8A8_SRGB = 12,
    FFX_API_SURFACE_FORMAT_B8G8R8A8_TYPELESS = 13,
    FFX_API_SURFACE_FORMAT_B8G8R8A8_UNORM = 14,
    FFX_API_SURFACE_FORMAT_B8G8R8A8_SRGB = 15,
    FFX_API_SURFACE_FORMAT_R11G11B10_FLOAT = 16,
    FFX_API_SURFACE_FORMAT_R10G10B10A2_UNORM = 17,
    FFX_API_SURFACE_FORMAT_R16G16_FLOAT = 18,
    FFX_API_SURFACE_FORMAT_R16G16_UINT = 19,
    FFX_API_SURFACE_FORMAT_R16G16_SINT = 20,
    FFX_API_SURFACE_FORMAT_R16_FLOAT = 21,
    FFX_API_SURFACE_FORMAT_R16_UINT = 22,
    FFX_API_SURFACE_FORMAT_R16_UNORM = 23,
    FFX_API_SURFACE_FORMAT_R16_SNORM = 24,
    FFX_API_SURFACE_FORMAT_R8_UNORM = 25,
    FFX_API_SURFACE_FORMAT_R8G8_UNORM = 26,
    FFX_API_SURFACE_FORMAT_R8G8_UINT = 27,
    FFX_API_SURFACE_FORMAT_R32_FLOAT = 28,
    FFX_API_SURFACE_FORMAT_R9G9B9E5_SHAREDEXP = 29,
    FFX_API_SURFACE_FORMAT_R16G16B16A16_TYPELESS = 30,
    FFX_API_SURFACE_FORMAT_R32G32_TYPELESS = 31,
    FFX_API_SURFACE_FORMAT_R10G10B10A2_TYPELESS = 32,
    FFX_API_SURFACE_FORMAT_R16G16_TYPELESS = 33,
    FFX_API_SURFACE_FORMAT_R16_TYPELESS = 34,
    FFX_API_SURFACE_FORMAT_R8_TYPELESS = 35,
    FFX_API_SURFACE_FORMAT_R8G8_TYPELESS = 36,
    FFX_API_SURFACE_FORMAT_R32_TYPELESS = 37,
    FFX_API_SURFACE_FORMAT_R32G32_UINT = 38,
    FFX_API_SURFACE_FORMAT_R8_SNORM = 39,
};

enum FfxApiResourceUsage {
    FFX_API_RESOURCE_USAGE_READ_ONLY = 0,
    FFX_API_RESOURCE_USAGE_RENDERTARGET = 1,
    FFX_API_RESOURCE_USAGE_UAV = 2,
    FFX_API_RESOURCE_USAGE_DEPTHTARGET = 4,
    FFX_API_RESOURCE_USAGE_INDIRECT = 8,
    FFX_API_RESOURCE_USAGE_ARRAYVIEW = 16,
    FFX_API_RESOURCE_USAGE_STENCILTARGET = 32,
    FFX_API_RESOURCE_USAGE_DCC_RENDERTARGET = 32768,
};

enum FfxApiResourceState {
    FFX_API_RESOURCE_STATE_COMMON = 1,
    FFX_API_RESOURCE_STATE_UNORDERED_ACCESS = 2,
    FFX_API_RESOURCE_STATE_COMPUTE_READ = 4,
    FFX_API_RESOURCE_STATE_PIXEL_READ = 8,
    FFX_API_RESOURCE_STATE_PIXEL_COMPUTE_READ = 12,
    FFX_API_RESOURCE_STATE_COPY_SRC = 16,
    FFX_API_RESOURCE_STATE_COPY_DEST = 32,
    FFX_API_RESOURCE_STATE_GENERIC_READ = 20,
    FFX_API_RESOURCE_STATE_INDIRECT_ARGUMENT = 64,
    FFX_API_RESOURCE_STATE_PRESENT = 128,
    FFX_API_RESOURCE_STATE_RENDER_TARGET = 256,
    FFX_API_RESOURCE_STATE_DEPTH_ATTACHMENT = 512,
};

enum FfxApiResourceDimension {
    FFX_API_RESOURCE_DIMENSION_TEXTURE_1D = 0,
    FFX_API_RESOURCE_DIMENSION_TEXTURE_2D = 1,
};

enum FfxApiResourceFlags {
    FFX_API_RESOURCE_FLAGS_NONE = 0,
    FFX_API_RESOURCE_FLAGS_ALIASABLE = 1,
    FFX_API_RESOURCE_FLAGS_UNDEFINED = 2,
};

enum FfxApiResourceType {
    FFX_API_RESOURCE_TYPE_BUFFER = 0,
    FFX_API_RESOURCE_TYPE_TEXTURE1D = 1,
    FFX_API_RESOURCE_TYPE_TEXTURE2D = 2,
    FFX_API_RESOURCE_TYPE_TEXTURE_CUBE = 3,
    FFX_API_RESOURCE_TYPE_TEXTURE3D = 4,
};

struct FfxApiDimensions2D {
    uint32_t width;
    uint32_t height;
};

struct FfxApiFloatCoords2D {
    float x;
    float y;
};

struct FfxApiResourceDescription {
    uint32_t type;
    uint32_t format;
    uint32_t width; /* union alias: uint32_t size; */
    uint32_t height; /* union alias: uint32_t stride; */
    uint32_t depth; /* union alias: uint32_t alignment; */
    uint32_t mipCount;
    uint32_t flags;
    uint32_t usage;
};

struct FfxApiResource {
    void* resource;
    struct FfxApiResourceDescription description;
    uint32_t state;
};

struct FfxApiEffectMemoryUsage {
    uint64_t totalUsageInBytes;
    uint64_t aliasableUsageInBytes;
};

struct FfxApiConstantBufferAllocation {
    struct FfxApiResource resource;
    uint64_t handle;
};

struct ffxCreateBackendDX12Desc {
    struct ffxApiHeader header;
    void* device;
};

struct ffxCreateBackendDX12AllocationCallbacksDesc {
    struct ffxApiHeader header;
    void* /* PfnFfxResourceAllocatorFunc */ pfnFfxResourceAllocator;
    void* /* PfnFfxResourceDeallocatorFunc */ pfnFfxResourceDeallocator;
    void* /* PfnFfxHeapAllocatorFunc */ pfnFfxHeapAllocator;
    void* /* PfnFfxHeapDeallocatorFunc */ pfnFfxHeapDeallocator;
    void* /* FfxApiConstantBufferAllocator */ pfnFfxConstantBufferAllocator;
};

struct ffxCreateBackendVKDesc_DEPRECATED {
    struct ffxApiHeader header;
    void* vkDevice;
    void* vkPhysicalDevice;
    void* vkDeviceProcAddr;
};

struct VkDeviceContext {
    void* vkDevice;
    void* vkPhysicalDevice;
    void* vkDeviceProcAddr;
};

struct ffxCreateBackendVKDesc {
    struct ffxApiHeader header;
    struct VkDeviceContext deviceContext;
};

struct ffxCreateBackendVKAllocationCallbacksDesc {
    struct ffxApiHeader header;
    void* /* PfnFfxResourceAllocatorFunc */ pfnFfxResourceAllocator;
    void* /* PfnFfxResourceDeallocatorFunc */ pfnFfxResourceDeallocator;
    void* /* FfxApiConstantBufferAllocator */ pfnFfxConstantBufferAllocator;
};

enum FfxApiUpscaleQualityMode {
    FFX_UPSCALE_QUALITY_MODE_NATIVEAA = 0,
    FFX_UPSCALE_QUALITY_MODE_QUALITY = 1,
    FFX_UPSCALE_QUALITY_MODE_BALANCED = 2,
    FFX_UPSCALE_QUALITY_MODE_PERFORMANCE = 3,
    FFX_UPSCALE_QUALITY_MODE_ULTRA_PERFORMANCE = 4,
};

enum FfxApiCreateContextUpscaleFlags {
    FFX_UPSCALE_ENABLE_HIGH_DYNAMIC_RANGE = 1,
    FFX_UPSCALE_ENABLE_DISPLAY_RESOLUTION_MOTION_VECTORS = 2,
    FFX_UPSCALE_ENABLE_MOTION_VECTORS_JITTER_CANCELLATION = 4,
    FFX_UPSCALE_ENABLE_DEPTH_INVERTED = 8,
    FFX_UPSCALE_ENABLE_DEPTH_INFINITE = 16,
    FFX_UPSCALE_ENABLE_AUTO_EXPOSURE = 32,
    FFX_UPSCALE_ENABLE_DYNAMIC_RESOLUTION = 64,
    FFX_UPSCALE_ENABLE_DEBUG_CHECKING = 128,
    FFX_UPSCALE_ENABLE_NON_LINEAR_COLORSPACE = 256,
    FFX_UPSCALE_ENABLE_DEBUG_VISUALIZATION = 512,
};

enum FfxApiDispatchFsrUpscaleFlags {
    FFX_UPSCALE_FLAG_DRAW_DEBUG_VIEW = 1,
    FFX_UPSCALE_FLAG_NON_LINEAR_COLOR_SRGB = 2,
    FFX_UPSCALE_FLAG_NON_LINEAR_COLOR_PQ = 4,
};

enum FfxApiDispatchUpscaleAutoreactiveFlags {
    FFX_UPSCALE_AUTOREACTIVEFLAGS_APPLY_TONEMAP = 1,
    FFX_UPSCALE_AUTOREACTIVEFLAGS_APPLY_INVERSETONEMAP = 2,
    FFX_UPSCALE_AUTOREACTIVEFLAGS_APPLY_THRESHOLD = 4,
    FFX_UPSCALE_AUTOREACTIVEFLAGS_USE_COMPONENTS_MAX = 8,
};

struct ffxCreateContextDescUpscale {
    struct ffxApiHeader header;
    uint32_t flags;
    struct FfxApiDimensions2D maxRenderSize;
    struct FfxApiDimensions2D maxUpscaleSize;
    void* /* ffxApiMessage */ fpMessage;
};

struct ffxDispatchDescUpscale {
    struct ffxApiHeader header;
    void* commandList;
    struct FfxApiResource color;
    struct FfxApiResource depth;
    struct FfxApiResource motionVectors;
    struct FfxApiResource exposure;
    struct FfxApiResource reactive;
    struct FfxApiResource transparencyAndComposition;
    struct FfxApiResource output;
    struct FfxApiFloatCoords2D jitterOffset;
    struct FfxApiFloatCoords2D motionVectorScale;
    struct FfxApiDimensions2D renderSize;
    struct FfxApiDimensions2D upscaleSize;
    uint8_t enableSharpening;
    float sharpness;
    float frameTimeDelta;
    float preExposure;
    uint8_t reset;
    float cameraNear;
    float cameraFar;
    float cameraFovAngleVertical;
    float viewSpaceToMetersFactor;
    uint32_t flags;
};

struct ffxQueryDescUpscaleGetUpscaleRatioFromQualityMode {
    struct ffxApiHeader header;
    uint32_t qualityMode;
    float* pOutUpscaleRatio;
};

struct ffxQueryDescUpscaleGetRenderResolutionFromQualityMode {
    struct ffxApiHeader header;
    uint32_t displayWidth;
    uint32_t displayHeight;
    uint32_t qualityMode;
    uint32_t* pOutRenderWidth;
    uint32_t* pOutRenderHeight;
};

struct ffxQueryDescUpscaleGetJitterPhaseCount {
    struct ffxApiHeader header;
    uint32_t renderWidth;
    uint32_t displayWidth;
    int32_t* pOutPhaseCount;
};

struct ffxQueryDescUpscaleGetJitterOffset {
    struct ffxApiHeader header;
    int32_t index;
    int32_t phaseCount;
    float* pOutX;
    float* pOutY;
};

struct ffxDispatchDescUpscaleGenerateReactiveMask {
    struct ffxApiHeader header;
    void* commandList;
    struct FfxApiResource colorOpaqueOnly;
    struct FfxApiResource colorPreUpscale;
    struct FfxApiResource outReactive;
    struct FfxApiDimensions2D renderSize;
    float scale;
    float cutoffThreshold;
    float binaryValue;
    uint32_t flags;
};

struct ffxConfigureDescUpscaleKeyValue {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t u64;
    void* ptr;
};

enum FfxApiConfigureUpscaleKey {
    FFX_API_CONFIGURE_UPSCALE_KEY_FVELOCITYFACTOR = 0,
    FFX_API_CONFIGURE_UPSCALE_KEY_FREACTIVENESSSCALE = 1,
    FFX_API_CONFIGURE_UPSCALE_KEY_FSHADINGCHANGESCALE = 2,
    FFX_API_CONFIGURE_UPSCALE_KEY_FACCUMULATIONADDEDPERFRAME = 3,
    FFX_API_CONFIGURE_UPSCALE_KEY_FMINDISOCCLUSIONACCUMULATION = 4,
};

struct ffxQueryDescUpscaleGetGPUMemoryUsage {
    struct ffxApiHeader header;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageUpscaler;
};

struct ffxQueryDescUpscaleGetGPUMemoryUsageV2 {
    struct ffxApiHeader header;
    void* device;
    struct FfxApiDimensions2D maxRenderSize;
    struct FfxApiDimensions2D maxUpscaleSize;
    uint32_t flags;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsageUpscaler;
};

enum FfxApiQueryResourceIdentifiers {
    FFX_API_QUERY_RESOURCE_INPUT_COLOR = 1,
    FFX_API_QUERY_RESOURCE_INPUT_DEPTH = 2,
    FFX_API_QUERY_RESOURCE_INPUT_MV = 4,
    FFX_API_QUERY_RESOURCE_INPUT_EXPOSURE = 8,
    FFX_API_QUERY_RESOURCE_INPUT_REACTIVEMASK = 16,
    FFX_API_QUERY_RESOURCE_INPUT_TRANSPARENCYCOMPOSITION = 32,
};

struct ffxQueryDescUpscaleGetResourceRequirements {
    struct ffxApiHeader header;
    uint64_t required_resources;
    uint64_t optional_resources;
};

struct ffxCreateContextDescUpscaleVersion {
    struct ffxApiHeader header;
    uint32_t version;
};

/* Native prototypes. The JVM uses the exact pointer descriptors in FsrFunctions. */
#ifdef CAELUM_NATIVE_PROTOTYPES
typedef void* ffxContext;
typedef uint32_t ffxReturnCode_t;
typedef struct ffxAllocationCallbacks ffxAllocationCallbacks;
typedef struct ffxApiHeader ffxCreateContextDescHeader;
typedef struct ffxApiHeader ffxConfigureDescHeader;
typedef struct ffxApiHeader ffxQueryDescHeader;
typedef struct ffxApiHeader ffxDispatchDescHeader;
typedef ffxReturnCode_t (*PfnFfxCreateContext)(ffxContext* context, ffxCreateContextDescHeader* desc, const ffxAllocationCallbacks* memCb);
typedef ffxReturnCode_t (*PfnFfxDestroyContext)(ffxContext* context, const ffxAllocationCallbacks* memCb);
typedef ffxReturnCode_t (*PfnFfxConfigure)(ffxContext* context, const ffxConfigureDescHeader* desc);
typedef ffxReturnCode_t (*PfnFfxQuery)(ffxContext* context, ffxQueryDescHeader* desc);
typedef ffxReturnCode_t (*PfnFfxDispatch)(ffxContext* context, const ffxDispatchDescHeader* desc);
#endif
