/* Caelum's Windows x64 ABI projection of Intel XeSS-SR v3.0.2.
 * See UPSTREAM.md, SURFACE.md and INTEL-LICENSE.txt. For code generation only.
 * Source declarations in xess.h and xess_d3d12.h are copyright Intel Corporation
 * (2021), and xess_vk.h is copyright Intel Corporation (2023).
 * Native objects are opaque borrowed pointers. Functions use scoped FFM lookups.
 * All records have natural alignment with the SDK's maximum packing of 8.
 */
#ifndef CAELUM_XESS_H
#define CAELUM_XESS_H
#include <stdint.h>

struct XessContextHandle;
struct ID3D12Resource;
struct ID3D12DescriptorHeap;
struct ID3D12Heap;
struct ID3D12PipelineLibrary;
struct VkImageView_T;
struct VkImage_T;
struct VkDeviceMemory_T;
struct VkPipelineCache_T;

enum XessQuality {
    ULTRA_PERFORMANCE = 100,
    PERFORMANCE = 101,
    BALANCED = 102,
    QUALITY = 103,
    ULTRA_QUALITY = 104,
    ULTRA_QUALITY_PLUS = 105,
    AA = 106
};

enum XessInitFlag {
    NONE = 0,
    HIGH_RES_MV = 1,
    INVERTED_DEPTH = 2,
    EXPOSURE_SCALE_TEXTURE = 4,
    RESPONSIVE_PIXEL_MASK = 8,
    USE_NDC_VELOCITY = 16,
    EXTERNAL_DESCRIPTOR_HEAP = 32,
    LDR_INPUT_COLOR = 64,
    JITTERED_MV = 128,
    ENABLE_AUTOEXPOSURE = 256
};

enum XessResult {
    WARNING_NONEXISTING_FOLDER = 1,
    WARNING_OLD_DRIVER = 2,
    SUCCESS = 0,
    ERROR_UNSUPPORTED_DEVICE = -1,
    ERROR_UNSUPPORTED_DRIVER = -2,
    ERROR_UNINITIALIZED = -3,
    ERROR_INVALID_ARGUMENT = -4,
    ERROR_DEVICE_OUT_OF_MEMORY = -5,
    ERROR_DEVICE = -6,
    ERROR_NOT_IMPLEMENTED = -7,
    ERROR_INVALID_CONTEXT = -8,
    ERROR_OPERATION_IN_PROGRESS = -9,
    ERROR_UNSUPPORTED = -10,
    ERROR_CANT_LOAD_LIBRARY = -11,
    ERROR_WRONG_CALL_ORDER = -12,
    ERROR_UNKNOWN = -1000
};

enum XessLogLevel {
    DEBUG = 0,
    INFO = 1,
    WARNING = 2,
    ERROR = 3
};

struct XessVersionInfo {
    uint16_t major;
    uint16_t minor;
    uint16_t patch;
    uint16_t reserved;
};

struct Xess2D {
    uint32_t x;
    uint32_t y;
};

struct XessPropertiesInfo {
    uint32_t requiredDescriptorCount;
    uint64_t tempBufferHeapSize;
    uint64_t tempTextureHeapSize;
};

struct XessD3D12InitParams {
    struct Xess2D outputResolution;
    enum XessQuality qualitySetting;
    uint32_t initFlags;
    uint32_t creationNodeMask;
    uint32_t visibleNodeMask;
    struct ID3D12Heap *pTempBufferHeap;
    uint64_t bufferHeapOffset;
    struct ID3D12Heap *pTempTextureHeap;
    uint64_t textureHeapOffset;
    struct ID3D12PipelineLibrary *pPipelineLibrary;
};

struct XessD3D12ExecuteParams {
    struct ID3D12Resource *pColorTexture;
    struct ID3D12Resource *pVelocityTexture;
    struct ID3D12Resource *pDepthTexture;
    struct ID3D12Resource *pExposureScaleTexture;
    struct ID3D12Resource *pResponsivePixelMaskTexture;
    struct ID3D12Resource *pOutputTexture;
    float jitterOffsetX;
    float jitterOffsetY;
    float exposureScale;
    uint32_t resetHistory;
    uint32_t inputWidth;
    uint32_t inputHeight;
    struct Xess2D inputColorBase;
    struct Xess2D inputMotionVectorBase;
    struct Xess2D inputDepthBase;
    struct Xess2D inputResponsiveMaskBase;
    struct Xess2D reserved0;
    struct Xess2D outputColorBase;
    struct ID3D12DescriptorHeap *pDescriptorHeap;
    uint32_t descriptorHeapOffset;
};

struct XessVkSubresourceRange {
    uint32_t aspectMask;
    uint32_t baseMipLevel;
    uint32_t levelCount;
    uint32_t baseArrayLayer;
    uint32_t layerCount;
};

struct XessVkImageViewInfo {
    struct VkImageView_T *imageView;
    struct VkImage_T *image;
    struct XessVkSubresourceRange subresourceRange;
    int32_t format;
    uint32_t width;
    uint32_t height;
};

struct XessVkInitParams {
    struct Xess2D outputResolution;
    enum XessQuality qualitySetting;
    uint32_t initFlags;
    uint32_t creationNodeMask;
    uint32_t visibleNodeMask;
    struct VkDeviceMemory_T *tempBufferHeap;
    uint64_t bufferHeapOffset;
    struct VkDeviceMemory_T *tempTextureHeap;
    uint64_t textureHeapOffset;
    struct VkPipelineCache_T *pipelineCache;
};

struct XessVkExecuteParams {
    struct XessVkImageViewInfo colorTexture;
    struct XessVkImageViewInfo velocityTexture;
    struct XessVkImageViewInfo depthTexture;
    struct XessVkImageViewInfo exposureScaleTexture;
    struct XessVkImageViewInfo responsivePixelMaskTexture;
    struct XessVkImageViewInfo outputTexture;
    float jitterOffsetX;
    float jitterOffsetY;
    float exposureScale;
    uint32_t resetHistory;
    uint32_t inputWidth;
    uint32_t inputHeight;
    struct Xess2D inputColorBase;
    struct Xess2D inputMotionVectorBase;
    struct Xess2D inputDepthBase;
    struct Xess2D inputResponsiveMaskBase;
    struct Xess2D reserved0;
    struct Xess2D outputColorBase;
};

/* Optional XeLL and XeSS-FG APIs, Intel Corporation (2024).
 * Log level values and the four version words match XeSS-SR.
 */
struct XellContextHandle;
enum XellResult {
    XELL_RESULT_SUCCESS = 0,
    XELL_RESULT_ERROR_UNSUPPORTED_DEVICE = -1,
    XELL_RESULT_ERROR_UNSUPPORTED_DRIVER = -2,
    XELL_RESULT_ERROR_UNINITIALIZED = -3,
    XELL_RESULT_ERROR_INVALID_ARGUMENT = -4,
    XELL_RESULT_ERROR_DEVICE = -6,
    XELL_RESULT_ERROR_NOT_IMPLEMENTED = -7,
    XELL_RESULT_ERROR_INVALID_CONTEXT = -8,
    XELL_RESULT_ERROR_UNSUPPORTED = -10,
    XELL_RESULT_ERROR_UNKNOWN = -1000
};
enum XellMarker {
    SIMULATION_START = 0,
    SIMULATION_END = 1,
    RENDERSUBMIT_START = 2,
    RENDERSUBMIT_END = 3,
    PRESENT_START = 4,
    PRESENT_END = 5,
    INPUT_SAMPLE = 6,
    MARKER_COUNT = 7
};
struct XellSleepParams {
    uint32_t minimumIntervalUs;
    /* MSVC x64 packs bLowLatencyMode, bLowLatencyBoost and reserved into one word. */
    uint32_t modeBits;
};
struct XellFrameReportInfo {
    uint32_t m_frame_id;
    uint64_t m_sim_start_ts;
    uint64_t m_sim_end_ts;
    uint64_t m_render_submit_start_ts;
    uint64_t m_render_submit_end_ts;
    uint64_t m_present_start_ts;
    uint64_t m_present_end_ts;
    uint64_t reserved1;
    uint64_t reserved2;
    uint64_t reserved3;
    uint64_t reserved4;
    uint64_t reserved5;
};

struct XefgSwapChainHandle;
struct IDXGISwapChain;
enum XefgResourceValidity {
    UNTIL_NEXT_PRESENT = 0,
    ONLY_NOW = 1,
    RV_COUNT = 2
};
enum XefgInitFlag {
    XEFG_NONE = 0,
    XEFG_INVERTED_DEPTH = 1,
    XEFG_EXTERNAL_DESCRIPTOR_HEAP = 2,
    XEFG_HIGH_RES_MV = 4,
    XEFG_USE_NDC_VELOCITY = 8,
    XEFG_JITTERED_MV = 16,
    XEFG_UITEXTURE_NOT_PREMUL_ALPHA = 32
};
enum XefgResourceType {
    HUDLESS_COLOR = 0,
    DEPTH = 1,
    MOTION_VECTOR = 2,
    UI = 3,
    BACKBUFFER = 4,
    RES_COUNT = 5
};
enum XefgResult {
    XEFG_SWAPCHAIN_RESULT_WARNING_OLD_DRIVER = 2,
    XEFG_SWAPCHAIN_RESULT_WARNING_TOO_FEW_FRAMES = 3,
    XEFG_SWAPCHAIN_RESULT_WARNING_FRAMES_ID_MISMATCH = 4,
    XEFG_SWAPCHAIN_RESULT_WARNING_MISSING_PRESENT_STATUS = 5,
    XEFG_SWAPCHAIN_RESULT_WARNING_RESOURCE_SIZES_MISMATCH = 6,
    XEFG_SWAPCHAIN_RESULT_SUCCESS = 0,
    XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED_DEVICE = -1,
    XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED_DRIVER = -2,
    XEFG_SWAPCHAIN_RESULT_ERROR_UNINITIALIZED = -3,
    XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_ARGUMENT = -4,
    XEFG_SWAPCHAIN_RESULT_ERROR_DEVICE_OUT_OF_MEMORY = -5,
    XEFG_SWAPCHAIN_RESULT_ERROR_DEVICE = -6,
    XEFG_SWAPCHAIN_RESULT_ERROR_NOT_IMPLEMENTED = -7,
    XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_CONTEXT = -8,
    XEFG_SWAPCHAIN_RESULT_ERROR_OPERATION_IN_PROGRESS = -9,
    XEFG_SWAPCHAIN_RESULT_ERROR_UNSUPPORTED = -10,
    XEFG_SWAPCHAIN_RESULT_ERROR_CANT_LOAD_LIBRARY = -11,
    XEFG_SWAPCHAIN_RESULT_ERROR_MISMATCH_INPUT_RESOURCES = -12,
    XEFG_SWAPCHAIN_RESULT_ERROR_INCORRECT_OUTPUT_RESOURCES = -13,
    XEFG_SWAPCHAIN_RESULT_ERROR_INCORRECT_INPUT_RESOURCES = -14,
    XEFG_SWAPCHAIN_RESULT_ERROR_LATENCY_REDUCTION_UNSUPPORTED = -15,
    XEFG_SWAPCHAIN_RESULT_ERROR_LATENCY_REDUCTION_FUNCTION_MISSING = -16,
    XEFG_SWAPCHAIN_RESULT_ERROR_HRESULT_FAILURE = -17,
    XEFG_SWAPCHAIN_RESULT_ERROR_DXGI_INVALID_CALL = -18,
    XEFG_SWAPCHAIN_RESULT_ERROR_POINTER_STILL_IN_USE = -19,
    XEFG_SWAPCHAIN_RESULT_ERROR_INVALID_DESCRIPTOR_HEAP = -20,
    XEFG_SWAPCHAIN_RESULT_ERROR_WRONG_CALL_ORDER = -21,
    XEFG_SWAPCHAIN_RESULT_ERROR_UNKNOWN = -1000
};
enum XefgUiMode {
    AUTO = 0,
    UI_NONE = 1,
    BACKBUFFER_UITEXTURE = 2,
    HUDLESS_UITEXTURE = 3,
    BACKBUFFER_HUDLESS = 4,
    BACKBUFFER_HUDLESS_UITEXTURE = 5
};
enum XefgUiCompositionState {
    DISABLED = 0,
    ENABLED = 1
};
struct XefgFrameConstantData {
    float viewMatrix[16];
    float projectionMatrix[16];
    float jitterOffsetX;
    float jitterOffsetY;
    float motionVectorScaleX;
    float motionVectorScaleY;
    uint32_t resetHistory;
    float frameRenderTime;
};
struct XefgPropertiesInfo {
    uint32_t requiredDescriptorCount;
    uint64_t tempBufferHeapSize;
    uint64_t tempTextureHeapSize;
    uint64_t constantBufferSize;
    uint32_t maxSupportedInterpolations;
};
struct XefgPresentStatusInfo {
    uint32_t framesPresented;
    enum XefgResult frameGenResult;
    uint32_t isFrameGenEnabled;
};
struct XefgD3D12InitParams {
    struct IDXGISwapChain *pApplicationSwapChain;
    uint32_t initFlags;
    uint32_t maxInterpolatedFrames;
    uint32_t creationNodeMask;
    uint32_t visibleNodeMask;
    struct ID3D12Heap *pTempBufferHeap;
    uint64_t bufferHeapOffset;
    struct ID3D12Heap *pTempTextureHeap;
    uint64_t textureHeapOffset;
    struct ID3D12PipelineLibrary *pPipelineLibrary;
    enum XefgUiMode uiMode;
};
struct XefgD3D12ResourceData {
    enum XefgResourceType type;
    enum XefgResourceValidity validity;
    struct Xess2D resourceBase;
    struct Xess2D resourceSize;
    struct ID3D12Resource *pResource;
    int32_t incomingState;
};
#endif
