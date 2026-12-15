/*
 * MIT, Copyright (C) 2026 Advanced Micro Devices, Inc. See LICENSE-AMD.txt.
 * D3D12 Ray Regeneration 1.2.1 declarations from tools/normalize_denoiser.py.
 * Parsed with the shared records in caelum_fsr.h.
 */
struct FfxApiFloatCoords3D {
    float x;
    float y;
    float z;
};

struct FfxApiFloat4 {
    float x;
    float y;
    float z;
    float w;
};

struct FfxApiMatrix4x4 {
    struct FfxApiFloat4 rows[4];
};

struct FfxApiFloatBounds {
    float min;
    float max;
};

struct ffxCreateContextDescDenoiser {
    struct ffxApiHeader header;
    uint32_t version;
    struct FfxApiDimensions2D maxRenderSize;
    uint32_t signalFlags;
    uint32_t checkerboardSignalFlags;
    uint32_t flags;
};

struct ffxConfigureDescDenoiserKeyValue {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t count;
    const void* data;
};

struct FfxApiDenoiserSignal {
    struct FfxApiResource input;
    struct FfxApiResource output;
    uint32_t checkerboardOrigin;
};

struct ffxDispatchDescDenoiser {
    struct ffxApiHeader header;
    void* commandList;
    struct FfxApiResource linearDepth;
    struct FfxApiResource motionVectors;
    struct FfxApiResource normals;
    struct FfxApiResource specularAlbedo;
    struct FfxApiResource diffuseAlbedo;
    struct FfxApiFloatCoords3D motionVectorScale;
    struct FfxApiFloatCoords2D jitterOffsets;
    struct FfxApiFloatCoords3D cameraPositionDelta;
    struct FfxApiMatrix4x4 view;
    struct FfxApiMatrix4x4 projection;
    struct FfxApiFloatBounds linearDepthBounds;
    struct FfxApiDimensions2D renderSize;
    uint32_t frameIndex;
    uint32_t flags;
};

struct ffxDispatchDescDenoiserDebugView {
    struct ffxApiHeader header;
    struct FfxApiResource output;
    struct FfxApiDimensions2D outputSize;
    uint32_t mode;
    uint32_t viewportIndex;
};

struct ffxDispatchDescDenoiserAmbientOcclusion {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxDispatchDescDenoiserDirectDiffuse {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxDispatchDescDenoiserDirectSpecular {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxDispatchDescDenoiserDominantLight {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
    struct FfxApiFloatCoords3D direction;
    struct FfxApiFloatCoords3D emission;
    float angularRadius;
};

struct ffxDispatchDescDenoiserIndirectDiffuse {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxDispatchDescDenoiserIndirectSpecular {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxDispatchDescDenoiserSpecularOcclusion {
    struct ffxApiHeader header;
    struct FfxApiDenoiserSignal signal;
};

struct ffxQueryDescDenoiserGetDefaultKeyValue {
    struct ffxApiHeader header;
    uint64_t key;
    uint64_t count;
    void* data;
};

struct ffxQueryDescDenoiserGetGPUMemoryUsage {
    struct ffxApiHeader header;
    void* device;
    struct FfxApiDimensions2D maxRenderSize;
    uint32_t signalFlags;
    uint32_t checkerboardSignalFlags;
    uint32_t flags;
    struct FfxApiEffectMemoryUsage* gpuMemoryUsage;
};

enum FfxApiCreateContextDenoiserFlags {
    FFX_DENOISER_ENABLE_DEBUGGING = 1,
    FFX_DENOISER_ENABLE_VALIDATION = 2,
};

enum FfxApiConfigureDenoiserKey {
    FFX_API_CONFIGURE_DENOISER_KEY_CROSS_BILATERAL_NORMAL_STRENGTH = 1,
    FFX_API_CONFIGURE_DENOISER_KEY_STABILITY_BIAS = 2,
    FFX_API_CONFIGURE_DENOISER_KEY_MAX_RADIANCE = 3,
    FFX_API_CONFIGURE_DENOISER_KEY_RADIANCE_CLIP_STD_K = 4,
    FFX_API_CONFIGURE_DENOISER_KEY_GAUSSIAN_KERNEL_RELAXATION = 5,
    FFX_API_CONFIGURE_DENOISER_KEY_DISOCCLUSION_THRESHOLD = 6,
    FFX_API_CONFIGURE_DENOISER_KEY_DEBUG_VIEW_LINEAR_DEPTH_BOUNDS = 7,
};

enum FfxApiDenoiserDebugViewMode {
    FFX_API_DENOISER_DEBUG_VIEW_MODE_OVERVIEW = 0,
    FFX_API_DENOISER_DEBUG_VIEW_MODE_FULLSCREEN_VIEWPORT = 1,
};

enum FfxApiDenoiserSignalFlags {
    FFX_DENOISER_SIGNAL_NONE = 0,
    FFX_DENOISER_SIGNAL_AMBIENT_OCCLUSION = 1,
    FFX_DENOISER_SIGNAL_DIRECT_DIFFUSE = 2,
    FFX_DENOISER_SIGNAL_DIRECT_SPECULAR = 4,
    FFX_DENOISER_SIGNAL_DOMINANT_LIGHT_VISIBILITY = 8,
    FFX_DENOISER_SIGNAL_INDIRECT_DIFFUSE = 16,
    FFX_DENOISER_SIGNAL_INDIRECT_SPECULAR = 32,
    FFX_DENOISER_SIGNAL_SPECULAR_OCCLUSION = 64,
};

enum FfxApiDispatchDenoiserFlags {
    FFX_DENOISER_DISPATCH_RESET = 1,
    FFX_DENOISER_DISPATCH_NON_ENCODED_ALBEDO = 2,
};
