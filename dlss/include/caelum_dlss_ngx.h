/* SPDX-License-Identifier: Apache-2.0
 * Caelum DLSS SR/RR bridge ABI 2, Windows x86-64 only. All opaque objects are
 * single-owner. Serialize calls on the render thread and wait for the GPU
 * before releasing a feature. All device and image handles are borrowed.
 */
#ifndef CAELUM_DLSS_NGX_H
#define CAELUM_DLSS_NGX_H
#include <stdint.h>

#define CDL_ABI_VERSION 2
#define CDL_SDK_VERSION 0x01360910 /* release fields (310 << 16) | (9 << 8) | 16 */
#define CDL_EXTENSION_NAME_SIZE 256

struct CdlProject {
    const char *projectId;       /* UTF-8 UUID, ignored with non-zero applicationId */
    const char *engineVersion;   /* UTF-8 */
    const uint16_t *dataPath;    /* UTF-16, writable directory */
    const uint16_t *featurePath; /* UTF-16, directory containing nvngx_dlss.dll */
    uint64_t applicationId;
    uint32_t featureId; /* NVSDK_NGX_Feature_SuperSampling or NVSDK_NGX_Feature_RayReconstruction */
};
struct CdlExtensions {
    char *names; /* capacity consecutive CDL_EXTENSION_NAME_SIZE byte slots, null to query */
    uint32_t capacity;
    uint32_t count;
};
struct CdlRequirements {
    uint32_t supportFlags;
    uint32_t minHardware;
    char minOSVersion[256];
};
struct CdlVkDevice {
    void *instance;
    void *physicalDevice;
    void *device;
    void *getInstanceProcAddr;
    void *getDeviceProcAddr;
};
struct CdlCapabilities {
    int32_t available;
    int32_t needsDriver;
    uint32_t minDriverMajor;
    uint32_t minDriverMinor;
    uint32_t featureInitResult;
    uint32_t needsDriverResult;
    uint32_t minDriverMajorResult;
    uint32_t minDriverMinorResult;
    uint32_t featureInitQueryResult;
};
struct CdlSettings {
    uint32_t outputWidth;
    uint32_t outputHeight;
    int32_t quality;
    uint32_t renderWidth;
    uint32_t renderHeight;
    uint32_t maxWidth;
    uint32_t maxHeight;
    uint32_t minWidth;
    uint32_t minHeight;
    float sharpness; /* deprecated, retained for compatibility */
};
struct CdlStats {
    uint64_t allocatedBytes;
    uint32_t optimizationLevel;
    uint32_t devBranch;
};
struct CdlCreate {
    uint32_t renderWidth;
    uint32_t renderHeight;
    uint32_t outputWidth;
    uint32_t outputHeight;
    int32_t quality;
    uint32_t flags;
    uint32_t preset;
    uint32_t creationNodeMask;
    uint32_t visibilityNodeMask;
    uint8_t outputSubrects;
    uint8_t packedRoughness; /* RR only, normals.w supplies roughness */
    uint8_t linearDepth;     /* RR only */
};
struct CdlFrame {
    uint32_t renderWidth;
    uint32_t renderHeight;
    float jitterX;
    float jitterY;
    float mvScaleX;
    float mvScaleY;
    float preExposure;
    float exposureScale;
    float frameTimeMs;
    float sharpness; /* deprecated, leave zero */
    uint32_t colorX;
    uint32_t colorY;
    uint32_t depthX;
    uint32_t depthY;
    uint32_t motionX;
    uint32_t motionY;
    uint32_t transparencyX; /* reserved */
    uint32_t transparencyY; /* reserved */
    uint32_t biasX;
    uint32_t biasY;
    uint32_t outputX;
    uint32_t outputY;
    uint8_t reset;
    uint8_t invertIndicatorX;
    uint8_t invertIndicatorY;
};
struct CdlD3D12Images {
    void *color;
    void *depth;
    void *motion;
    void *output;
    void *exposure;
    void *bias;
    void *transparency; /* reserved */
};
struct CdlVkImage {
    void *image;
    void *view;
    int32_t format;
    uint32_t width;
    uint32_t height;
    uint32_t aspectMask;
    uint32_t baseMipLevel;
    uint32_t levelCount;
    uint32_t baseArrayLayer;
    uint32_t layerCount;
};
struct CdlVkImages {
    struct CdlVkImage color;
    struct CdlVkImage depth;
    struct CdlVkImage motion;
    struct CdlVkImage output;
    struct CdlVkImage exposure; /* all-zero for unused images */
    struct CdlVkImage bias;
    struct CdlVkImage transparency; /* reserved */
};

struct CdlD3D12Denoise {
    struct CdlD3D12Images images;
    void *diffuseAlbedo;
    void *specularAlbedo;
    void *normals;
    void *roughness;
    void *diffuseHitDistance;
    void *specularHitDistance;
    float worldToView[16];
    float viewToClip[16];
};
struct CdlVkDenoise {
    struct CdlVkImages images;
    struct CdlVkImage diffuseAlbedo;
    struct CdlVkImage specularAlbedo;
    struct CdlVkImage normals;
    struct CdlVkImage roughness;
    struct CdlVkImage diffuseHitDistance;
    struct CdlVkImage specularHitDistance;
    float worldToView[16];
    float viewToClip[16];
};

#ifndef CAELUM_DLSS_CODEGEN
/* Raw functions use FFM ADDRESS, never Caelum's integer pointer carrier. */
#if defined(CDL_BUILD)
# define CDL_EXPORT __declspec(dllexport)
#else
# define CDL_EXPORT
#endif
#ifdef __cplusplus
extern "C" {
#endif
struct CdlSession;
struct CdlParameters;
struct CdlFeature;

/* Call result = (bridge error << 32) | raw NGX result. A bridge-only error
 * leaves the low word zero. The diagnostic is valid until the next call
 * on this thread. Copy it before running cleanup. */
enum CdlError {
    CDL_OK = 0,
    CDL_BAD_ARGUMENT = 1,
    CDL_WRONG_OWNER = 2,
    CDL_IN_USE = 3,
    CDL_BAD_OUTPUT = 4,
    CDL_EXCEPTION = 5,
    CDL_CAPACITY = 6
};

CDL_EXPORT uint32_t cdl_abi_version(void);
CDL_EXPORT uint32_t cdl_sdk_version(void);
CDL_EXPORT uint32_t cdl_ngx_version(void);
CDL_EXPORT const char *cdl_last_error(void);

CDL_EXPORT uint64_t cdl_vk_instance_extensions(const struct CdlProject *, struct CdlExtensions *);
CDL_EXPORT uint64_t cdl_vk_device_extensions(const struct CdlProject *, void *instance, void *physicalDevice, struct CdlExtensions *);
CDL_EXPORT uint64_t cdl_d3d12_requirements(const struct CdlProject *, void *adapter, struct CdlRequirements *);
CDL_EXPORT uint64_t cdl_vk_requirements(const struct CdlProject *, void *instance, void *physicalDevice, struct CdlRequirements *);
CDL_EXPORT uint64_t cdl_init_d3d12(const struct CdlProject *, void *device, struct CdlSession **);
CDL_EXPORT uint64_t cdl_init_vk(const struct CdlProject *, const struct CdlVkDevice *, struct CdlSession **);

CDL_EXPORT uint64_t cdl_get_capabilities(struct CdlSession *, struct CdlParameters **);
CDL_EXPORT uint64_t cdl_read_capabilities(struct CdlSession *, struct CdlParameters *, struct CdlCapabilities *);
CDL_EXPORT uint64_t cdl_optimal(struct CdlSession *, struct CdlParameters *, struct CdlSettings *);
CDL_EXPORT uint64_t cdl_stats(struct CdlSession *, struct CdlParameters *, struct CdlStats *);
CDL_EXPORT uint64_t cdl_allocate(struct CdlSession *, struct CdlParameters **);
CDL_EXPORT uint64_t cdl_create_d3d12(struct CdlSession *, void *command, struct CdlParameters *, const struct CdlCreate *, struct CdlFeature **);
CDL_EXPORT uint64_t cdl_create_vk(struct CdlSession *, void *command, struct CdlParameters *, const struct CdlCreate *, struct CdlFeature **);
CDL_EXPORT uint64_t cdl_evaluate_d3d12(struct CdlSession *, void *command, struct CdlFeature *, const struct CdlFrame *, const struct CdlD3D12Images *);
CDL_EXPORT uint64_t cdl_evaluate_vk(struct CdlSession *, void *command, struct CdlFeature *, const struct CdlFrame *, const struct CdlVkImages *);
CDL_EXPORT uint64_t cdl_evaluate_dlssd_d3d12(struct CdlSession *, void *command, struct CdlFeature *, const struct CdlFrame *, struct CdlD3D12Denoise *);
CDL_EXPORT uint64_t cdl_evaluate_dlssd_vk(struct CdlSession *, void *command, struct CdlFeature *, const struct CdlFrame *, struct CdlVkDenoise *);

/* A validated release, destroy or shutdown consumes its owner even on SDK failure. */
CDL_EXPORT uint64_t cdl_release(struct CdlSession *, struct CdlFeature *);
CDL_EXPORT uint64_t cdl_destroy(struct CdlSession *, struct CdlParameters *);
CDL_EXPORT uint64_t cdl_shutdown(struct CdlSession *);
#ifdef __cplusplus
}
#endif
#endif
#endif
