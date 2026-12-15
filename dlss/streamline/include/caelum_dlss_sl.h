/* SPDX-License-Identifier: Apache-2.0
 * Caelum Streamline bridge ABI 1. Windows x86-64, single graphics thread.
 * Pointers are borrowed unless marked owned. Negative return codes are
 * bridge diagnostics, nonnegative returns preserve sl::Result verbatim.
 */
#ifndef CAELUM_DLSS_SL_H
#define CAELUM_DLSS_SL_H
#include <stdint.h>

#define CSL_ABI_VERSION 1
#define CSL_SDK_VERSION 0x020e10
#define CSL_REPORT_COUNT 64

struct CslConfig {
    const uint16_t *pluginPath; /* absolute UTF-16 x64 production directory */
    const uint16_t *dataPath;
    const char *projectId;
    const char *engineVersion;
    uint32_t vulkan;
    uint32_t frameGeneration;
    uint32_t superResolution;
};
struct CslDispatch {
    void *createDXGIFactory;
    void *createDXGIFactory1;
    void *createDXGIFactory2;
    void *d3d12CreateDevice;
    void *vkGetInstanceProcAddr;
    void *vkGetDeviceProcAddr;
};
struct CslVersion {
    uint32_t major;
    uint32_t minor;
    uint32_t build;
};
struct CslRequirements {
    uint32_t flags;
    uint32_t maxNumCPUThreads;
    uint32_t maxNumViewports;
    uint32_t numRequiredTags;
    const uint32_t *requiredTags;
    struct CslVersion osVersionDetected;
    struct CslVersion osVersionRequired;
    struct CslVersion driverVersionDetected;
    struct CslVersion driverVersionRequired;
    uint32_t vkNumComputeQueuesRequired;
    uint32_t vkNumGraphicsQueuesRequired;
    uint32_t vkNumOpticalFlowQueuesRequired;
    uint32_t vkNumDeviceExtensions;
    const char **vkDeviceExtensions;
    uint32_t vkNumInstanceExtensions;
    const char **vkInstanceExtensions;
    uint32_t vkNumFeatures12;
    const char **vkFeatures12;
    uint32_t vkNumFeatures13;
    const char **vkFeatures13;
};
struct CslFeatureVersion {
    struct CslVersion streamline;
    struct CslVersion ngx;
};
struct CslReflexOptions {
    uint32_t mode;
    uint32_t frameLimitUs;
    uint32_t useMarkersToOptimize;
    uint32_t virtualKey;
    uint32_t idThread;
};
struct CslReflexReport {
    uint64_t frameID;
    uint64_t inputSampleTime;
    uint64_t simStartTime;
    uint64_t simEndTime;
    uint64_t renderSubmitStartTime;
    uint64_t renderSubmitEndTime;
    uint64_t presentStartTime;
    uint64_t presentEndTime;
    uint64_t driverStartTime;
    uint64_t driverEndTime;
    uint64_t osRenderQueueStartTime;
    uint64_t osRenderQueueEndTime;
    uint64_t gpuRenderStartTime;
    uint64_t gpuRenderEndTime;
    uint32_t gpuActiveRenderTimeUs;
    uint32_t gpuFrameTimeUs;
    uint64_t cameraConstructedTime;
    uint32_t crossAdapterCopyTimeUs;
};
struct CslReflexState {
    uint32_t lowLatencyAvailable;
    uint32_t latencyReportAvailable;
    uint32_t statsWindowMessage;
    uint32_t flashIndicatorDriverControlled;
};
struct CslCamera {
    float worldToView[16];
    float viewToClip[16];
    float prevWorldToView[16];
    float prevViewToClip[16];
};
struct CslFrame {
    void *token; /* borrowed SDK token, valid for the current frame only */
    uint32_t frameId;
};

struct CslDlssGOptions {
    uint32_t mode;
    uint32_t numFramesToGenerate;
    uint32_t flags;
    uint32_t dynamicResWidth;
    uint32_t dynamicResHeight;
    uint32_t numBackBuffers;
    uint32_t mvecDepthWidth;
    uint32_t mvecDepthHeight;
    uint32_t colorWidth;
    uint32_t colorHeight;
    uint32_t colorBufferFormat;
    uint32_t mvecBufferFormat;
    uint32_t depthBufferFormat;
    uint32_t hudLessBufferFormat;
    uint32_t uiBufferFormat;
    uint32_t queueParallelismMode;
    uint32_t enableUserInterfaceRecomposition;
    float dynamicTargetFrameRate;
};
struct CslDlssGState {
    uint64_t estimatedVRAMUsageInBytes;
    uint32_t status;
    uint32_t minWidthOrHeight;
    uint32_t numFramesActuallyPresented;
    uint32_t numFramesToGenerateMax;
    uint32_t vsyncSupportAvailable;
    void *inputsProcessingCompletionFence;
    uint64_t lastPresentInputsProcessingCompletionFenceValue;
    uint32_t dynamicMFGSupported;
    int32_t lastApiError;
};
struct CslDlssOptions {
    uint32_t mode;
    uint32_t outputWidth;
    uint32_t outputHeight;
    float preExposure;
    float exposureScale;
    uint32_t hdr;
    uint32_t invertX;
    uint32_t invertY;
    uint32_t preset;
    uint32_t autoExposure;
    uint32_t alphaUpscaling;
};
struct CslDlssSettings {
    uint32_t renderWidth;
    uint32_t renderHeight;
    float sharpness;
    uint32_t minWidth;
    uint32_t minHeight;
    uint32_t maxWidth;
    uint32_t maxHeight;
};
struct CslConstants {
    float cameraViewToClip[16];
    float clipToCameraView[16];
    float clipToLensClip[16];
    float clipToPrevClip[16];
    float prevClipToClip[16];
    float jitterX;
    float jitterY;
    float mvScaleX;
    float mvScaleY;
    float pinholeX;
    float pinholeY;
    float cameraPos[3];
    float cameraUp[3];
    float cameraRight[3];
    float cameraFwd[3];
    float cameraNear;
    float cameraFar;
    float cameraFov;
    float cameraAspectRatio;
    float motionVectorsInvalidValue;
    float minRelativeLinearDepthObjectSeparation;
    uint32_t depthInverted;
    uint32_t cameraMotionIncluded;
    uint32_t motionVectors3D;
    uint32_t reset;
    uint32_t orthographicProjection;
    uint32_t motionVectorsDilated;
    uint32_t motionVectorsJittered;
};
struct CslTag {
    uint32_t type;
    uint32_t lifecycle;
    void *resource; /* null removes the tag */
    void *memory;
    void *view;
    uint32_t state;
    uint32_t width;
    uint32_t height;
    uint32_t nativeFormat;
    uint32_t mipLevels;
    uint32_t arrayLayers;
    uint32_t flags;
    uint32_t usage;
    uint32_t top;
    uint32_t left;
    uint32_t extentWidth;
    uint32_t extentHeight;
};

#ifndef CAELUM_DLSS_CODEGEN
#ifdef CSL_BUILD
# define CSL_EXPORT __declspec(dllexport)
#else
# define CSL_EXPORT
#endif
#ifdef __cplusplus
extern "C" {
#endif
struct CslSession;
enum CslError {
    CSL_INVALID = -1, CSL_OWNER = -2, CSL_DLL = -3, CSL_SIGNATURE = -4,
    CSL_SYMBOL = -5, CSL_EXCEPTION = -6, CSL_COM = -7, CSL_TOKEN = -8
};
CSL_EXPORT uint32_t csl_abi_version(void);
CSL_EXPORT uint32_t csl_sdk_version(void);
CSL_EXPORT const char *csl_last_error(void);
CSL_EXPORT int32_t csl_open(const struct CslConfig *, struct CslSession **, struct CslDispatch *);
CSL_EXPORT int32_t csl_shutdown(struct CslSession *);
CSL_EXPORT int32_t csl_close(struct CslSession *);
CSL_EXPORT int32_t csl_requirements(struct CslSession *, uint32_t feature, struct CslRequirements *);
CSL_EXPORT int32_t csl_feature_version(struct CslSession *, uint32_t feature, struct CslFeatureVersion *);
CSL_EXPORT int32_t csl_support(struct CslSession *, uint32_t feature, void *adapter);
CSL_EXPORT int32_t csl_loaded(struct CslSession *, uint32_t feature, uint32_t *loaded);
CSL_EXPORT int32_t csl_set_device(struct CslSession *, void *device);
/* Upgrade takes a borrowed pointer in a slot and replaces it with a new owned reference on success. */
CSL_EXPORT int32_t csl_upgrade(struct CslSession *, void **interfaceSlot);
CSL_EXPORT int32_t csl_native(struct CslSession *, void *proxy, void **underlying);
CSL_EXPORT int32_t csl_reflex_options(struct CslSession *, const struct CslReflexOptions *);
CSL_EXPORT int32_t csl_reflex_state(struct CslSession *, struct CslReflexState *, struct CslReflexReport *reports, uint32_t capacity);
CSL_EXPORT int32_t csl_pcl_options(struct CslSession *, uint32_t virtualKey, uint32_t idThread);
CSL_EXPORT int32_t csl_pcl_state(struct CslSession *, uint32_t *statsWindowMessage);
CSL_EXPORT int32_t csl_begin(struct CslSession *, uint32_t frameId, struct CslFrame *);
CSL_EXPORT int32_t csl_sleep(struct CslSession *, const struct CslFrame *);
CSL_EXPORT int32_t csl_marker(struct CslSession *, const struct CslFrame *, uint32_t marker);
CSL_EXPORT int32_t csl_camera(struct CslSession *, const struct CslFrame *, uint32_t viewport, const struct CslCamera *);
CSL_EXPORT int32_t csl_predicted_camera(struct CslSession *, const struct CslFrame *, uint32_t viewport, struct CslCamera *);
CSL_EXPORT int32_t csl_dlss_g_options(struct CslSession *, uint32_t viewport, const struct CslDlssGOptions *);
CSL_EXPORT int32_t csl_dlss_g_state(struct CslSession *, uint32_t viewport, const struct CslDlssGOptions *, struct CslDlssGState *);
CSL_EXPORT int32_t csl_dlss_options(struct CslSession *, uint32_t viewport, const struct CslDlssOptions *);
CSL_EXPORT int32_t csl_dlss_optimal(struct CslSession *, const struct CslDlssOptions *, struct CslDlssSettings *);
CSL_EXPORT int32_t csl_dlss_state(struct CslSession *, uint32_t viewport, uint64_t *vramBytes);
CSL_EXPORT int32_t csl_constants(struct CslSession *, const struct CslFrame *, uint32_t viewport, const struct CslConstants *);
CSL_EXPORT int32_t csl_tag(struct CslSession *, const struct CslFrame *, uint32_t viewport, void *command, const struct CslTag *, uint32_t count);
CSL_EXPORT int32_t csl_evaluate_dlss(struct CslSession *, const struct CslFrame *, uint32_t viewport, void *command);
CSL_EXPORT int32_t csl_free_resources(struct CslSession *, uint32_t viewport, uint32_t feature);
#ifdef __cplusplus
}
#endif
#endif
#endif
