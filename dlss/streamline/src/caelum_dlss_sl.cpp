/* SPDX-License-Identifier: Apache-2.0 */
#define CSL_BUILD
#include "caelum_dlss_sl.h"
#include <windows.h>
#include <dxgi.h>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <exception>
#include <memory>
#include <string>
#include <type_traits>
#include <vector>
#include <sl.h>
#include <sl_security.h>
#include <sl_reflex.h>
#include <sl_pcl.h>
#include <sl_dlss.h>
#include <sl_dlss_g.h>
#include "sl_conversions.hpp"

static_assert(sizeof(void*) == 8 && sizeof(wchar_t) == 2);
static_assert(sl::kSDKVersion == UINT64_C(0x0002000e0010fedc));
static_assert(sl::kReflexFrameReportCount == CSL_REPORT_COUNT);
static_assert(sizeof(sl::float4x4) == 16 * sizeof(float) && std::is_trivially_copyable_v<sl::float4x4>);

#define CSL_CORE(X) \
    X(slInit) X(slShutdown) X(slGetFeatureRequirements) X(slGetFeatureVersion) \
    X(slIsFeatureSupported) X(slIsFeatureLoaded) X(slGetFeatureFunction) \
    X(slSetD3DDevice) X(slUpgradeInterface) X(slGetNativeInterface) X(slGetNewFrameToken) \
    X(slSetConstants) X(slSetTagForFrame) X(slEvaluateFeature) X(slFreeResources)
#define CSL_PLUGIN(X) \
    X(slReflexGetState) X(slReflexSleep) X(slReflexSetOptions) \
    X(slReflexSetCameraData) X(slReflexGetPredictedCameraData) \
    X(slPCLGetState) X(slPCLSetOptions) X(slPCLSetMarker) \
    X(slDLSSGSetOptions) X(slDLSSGGetState) \
    X(slDLSSSetOptions) X(slDLSSGetOptimalSettings) X(slDLSSGetState)

struct CslSession {
    HMODULE interposer{};
    DWORD thread = GetCurrentThreadId();
    bool running{};
    bool vulkan{};
    void* device{};
    sl::FrameToken* token{};
    std::wstring plugins, data;
    std::string project, engine;
    const wchar_t* searchPath{};
    sl::Feature features[4] = {sl::kFeatureReflex, sl::kFeaturePCL};
#define CSL_DECLARE(name) PFun_##name* name{};
    CSL_CORE(CSL_DECLARE)
    CSL_PLUGIN(CSL_DECLARE)
#undef CSL_DECLARE
    ~CslSession() { if (interposer) FreeLibrary(interposer); }
};

namespace {
thread_local char diagnostic[1024]{};
SRWLOCK lock = SRWLOCK_INIT;
CslSession* active{};
// The SDK may report presentation errors from its own thread. Never upcall a confined JVM arena.
std::atomic<int32_t> presentationError{};
void onPresentationError(const sl::APIError& error) noexcept {
    static_assert(sizeof(error) == sizeof(int32_t));
    int32_t code{};
    std::memcpy(&code, &error, sizeof(code));
    presentationError.store(code);
}

struct Lock {
    Lock() { AcquireSRWLockExclusive(&lock); }
    ~Lock() { ReleaseSRWLockExclusive(&lock); }
};

int32_t fail(int32_t code, const char* detail, unsigned long system = 0) noexcept {
    std::snprintf(diagnostic, sizeof diagnostic, "%s (code %d, system %lu)", detail, code, system);
    return code;
}

template<class Op> int32_t boundary(const char* operation, Op&& op) noexcept {
    Lock guard;
    diagnostic[0] = 0;
    try {
        const int32_t status = op();
        if (status != 0 && !diagnostic[0]) fail(status, operation);
        return status;
    } catch (const std::exception& e) {
        return fail(CSL_EXCEPTION, e.what());
    } catch (...) {
        return fail(CSL_EXCEPTION, operation);
    }
}

int32_t result(sl::Result r) noexcept { return static_cast<int32_t>(r); }

bool owns(const CslSession* s) noexcept {
    return s && s == active && s->thread == GetCurrentThreadId();
}

bool current(const CslSession* s, const CslFrame* frame) noexcept {
    return frame && s->token && frame->token == s->token && frame->frameId == uint32_t(*s->token);
}

template<class T> int32_t plugin(CslSession* s, sl::Feature feature, const char* name, T*& fn) {
    if (!s->device) return fail(CSL_INVALID, "Streamline device not set");
    if (fn) return 0;
    void* address{};
    const auto code = result(s->slGetFeatureFunction(feature, name, address));
    if (code != 0 || !address) return fail(code ? code : CSL_SYMBOL, name);
    fn = reinterpret_cast<T*>(address);
    return 0;
}

CslVersion version(const sl::Version& v) { return {v.major, v.minor, v.build}; }
bool validKey(uint32_t key) { return key == 0 || (key >= 0x7c && key <= 0x7e); }

int32_t load(CslSession& s, CslDispatch& dispatch) {
    const auto file = s.plugins + L"\\sl.interposer.dll";
    if (!sl::security::verifyEmbeddedSignature(file.c_str()))
        return fail(CSL_SIGNATURE, "Untrusted Streamline interposer");
    s.interposer = LoadLibraryExW(file.c_str(), nullptr, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!s.interposer) return fail(CSL_DLL, "LoadLibraryExW(sl.interposer.dll)", GetLastError());
    std::wstring path(32768, L'\0');
    const auto count = GetModuleFileNameW(s.interposer, path.data(), static_cast<DWORD>(path.size()));
    if (!count || count >= path.size() || _wcsicmp(path.c_str(), file.c_str()) != 0)
        return fail(CSL_DLL, "Unexpected interposer module path", GetLastError());
#define RESOLVE(field, name) \
    field = reinterpret_cast<decltype(field)>(GetProcAddress(s.interposer, #name)); \
    if (!field) return fail(CSL_SYMBOL, #name, GetLastError());
#define CORE(name) RESOLVE(s.name, name)
    CSL_CORE(CORE)
#undef CORE
    if (s.vulkan) {
        RESOLVE(dispatch.vkGetInstanceProcAddr, vkGetInstanceProcAddr)
        RESOLVE(dispatch.vkGetDeviceProcAddr, vkGetDeviceProcAddr)
    } else {
        RESOLVE(dispatch.createDXGIFactory, CreateDXGIFactory)
        RESOLVE(dispatch.createDXGIFactory1, CreateDXGIFactory1)
        RESOLVE(dispatch.createDXGIFactory2, CreateDXGIFactory2)
        RESOLVE(dispatch.d3d12CreateDevice, D3D12CreateDevice)
    }
#undef RESOLVE
    return 0;
}
} // namespace

#define CALL(...) return boundary(__func__, [&]() -> int32_t { \
    if (!owns(s) || !s->running) return CSL_OWNER; \
    __VA_ARGS__ })
#define NEED(feature, name) \
    if (const auto code = plugin(s, sl::feature, #name, s->name)) return code
#define TOKEN() if (!current(s, frame)) return CSL_TOKEN

uint32_t csl_abi_version() { return CSL_ABI_VERSION; }
uint32_t csl_sdk_version() { return (SL_VERSION_MAJOR << 16) | (SL_VERSION_MINOR << 8) | SL_VERSION_PATCH; }
const char* csl_last_error() { return diagnostic; }

int32_t csl_open(const CslConfig* cfg, CslSession** out, CslDispatch* dispatch) {
    return boundary(__func__, [&]() -> int32_t {
        if (active) return CSL_OWNER;
        if (!cfg || !out || !dispatch || !cfg->pluginPath || !cfg->dataPath || !cfg->projectId ||
            !cfg->engineVersion || cfg->vulkan > 1 || cfg->frameGeneration > 1 || cfg->superResolution > 1)
            return CSL_INVALID;
        *out = nullptr;
        *dispatch = {};
        auto s = std::make_unique<CslSession>();
        presentationError.store(0);
        s->vulkan = cfg->vulkan != 0;
        s->plugins = reinterpret_cast<const wchar_t*>(cfg->pluginPath);
        s->data = reinterpret_cast<const wchar_t*>(cfg->dataPath);
        s->project = cfg->projectId;
        s->engine = cfg->engineVersion;
        s->searchPath = s->plugins.c_str();
        CslDispatch symbols{};
        if (const auto code = load(*s, symbols)) return code;

        sl::Preferences prefs{};
        prefs.flags = sl::PreferenceFlags::eDisableCLStateTracking | sl::PreferenceFlags::eUseFrameBasedResourceTagging;
        if (!s->vulkan) prefs.flags |= sl::PreferenceFlags::eUseDXGIFactoryProxy;
        prefs.renderAPI = s->vulkan ? sl::RenderAPI::eVulkan : sl::RenderAPI::eD3D12;
        prefs.engine = sl::EngineType::eCustom;
        prefs.engineVersion = s->engine.c_str();
        prefs.projectId = s->project.c_str();
        prefs.pathsToPlugins = &s->searchPath;
        prefs.numPathsToPlugins = 1;
        prefs.pathToLogsAndData = s->data.c_str();
        prefs.featuresToLoad = s->features;
        prefs.numFeaturesToLoad = 2;
        if (cfg->frameGeneration) s->features[prefs.numFeaturesToLoad++] = sl::kFeatureDLSS_G;
        if (cfg->superResolution) s->features[prefs.numFeaturesToLoad++] = sl::kFeatureDLSS;
        if (const auto code = result(s->slInit(prefs, sl::kSDKVersion))) return fail(code, "slInit");
        s->running = true;
        *dispatch = symbols;
        *out = active = s.release();
        return 0;
    });
}

int32_t csl_shutdown(CslSession* s) {
    CALL(
        s->running = false;
        s->token = nullptr;
        return result(s->slShutdown());
    );
}

int32_t csl_close(CslSession* s) {
    return boundary(__func__, [&]() -> int32_t {
        if (!owns(s)) return CSL_OWNER;
        std::unique_ptr<CslSession> owned(s);
        active = nullptr;
        return s->running ? result(s->slShutdown()) : 0;
    });
}

int32_t csl_requirements(CslSession* s, uint32_t feature, CslRequirements* out) {
    CALL(
        if (!out) return CSL_INVALID;
        sl::FeatureRequirements r{};
        if (const auto code = result(s->slGetFeatureRequirements(feature, r))) return code;
        *out = { static_cast<uint32_t>(r.flags), r.maxNumCPUThreads, r.maxNumViewports,
            r.numRequiredTags, r.requiredTags, version(r.osVersionDetected), version(r.osVersionRequired),
            version(r.driverVersionDetected), version(r.driverVersionRequired), r.vkNumComputeQueuesRequired,
            r.vkNumGraphicsQueuesRequired, r.vkNumOpticalFlowQueuesRequired, r.vkNumDeviceExtensions,
            r.vkDeviceExtensions, r.vkNumInstanceExtensions, r.vkInstanceExtensions, r.vkNumFeatures12,
            r.vkFeatures12, r.vkNumFeatures13, r.vkFeatures13 };
        return 0;
    );
}

int32_t csl_feature_version(CslSession* s, uint32_t feature, CslFeatureVersion* out) {
    CALL(
        if (!out) return CSL_INVALID;
        sl::FeatureVersion v{};
        if (const auto code = result(s->slGetFeatureVersion(feature, v))) return code;
        *out = {version(v.versionSL), version(v.versionNGX)};
        return 0;
    );
}

int32_t csl_support(CslSession* s, uint32_t feature, void* adapter) {
    CALL(
        if (!adapter) return CSL_INVALID;
        sl::AdapterInfo info{};
        DXGI_ADAPTER_DESC desc{};
        if (s->vulkan) {
            info.vkPhysicalDevice = adapter;
        } else {
            const HRESULT hr = static_cast<IDXGIAdapter*>(adapter)->GetDesc(&desc);
            if (FAILED(hr)) return fail(CSL_COM, "IDXGIAdapter::GetDesc", hr);
            info.deviceLUID = reinterpret_cast<uint8_t*>(&desc.AdapterLuid);
            info.deviceLUIDSizeInBytes = sizeof desc.AdapterLuid;
        }
        return result(s->slIsFeatureSupported(feature, info));
    );
}

int32_t csl_loaded(CslSession* s, uint32_t feature, uint32_t* loaded) {
    CALL(
        if (!loaded) return CSL_INVALID;
        bool value{};
        const auto code = result(s->slIsFeatureLoaded(feature, value));
        *loaded = value;
        return code;
    );
}

int32_t csl_set_device(CslSession* s, void* device) {
    CALL(
        if (!device || s->device) return CSL_INVALID;
        // sl_helpers_vk.h prohibits slSetVulkanInfo for interposed vkCreateInstance/vkCreateDevice.
        if (!s->vulkan) {
            if (const auto code = result(s->slSetD3DDevice(device))) return code;
        }
        s->device = device;
        return 0;
    );
}

int32_t csl_upgrade(CslSession* s, void** object) {
    CALL(
        if (s->vulkan || !object || !*object) return CSL_INVALID;
        // New proxies retain the native object in their constructor. A no-op
        // upgrade leaves the same pointer, so only that path needs an AddRef.
        auto original = static_cast<IUnknown*>(*object);
        const auto code = result(s->slUpgradeInterface(object));
        if (!code && *object == original) original->AddRef();
        return code;
    );
}

int32_t csl_native(CslSession* s, void* proxy, void** underlying) {
    CALL(
        if (s->vulkan || !proxy || !underlying) return CSL_INVALID;
        return result(s->slGetNativeInterface(proxy, underlying));
    );
}

int32_t csl_reflex_options(CslSession* s, const CslReflexOptions* in) {
    CALL(
        if (!in || in->mode >= sl::ReflexMode_eCount || !validKey(in->virtualKey) || in->useMarkersToOptimize > 1)
            return CSL_INVALID;
        NEED(kFeatureReflex, slReflexSetOptions);
        sl::ReflexOptions options{};
        options.mode = static_cast<sl::ReflexMode>(in->mode);
        options.frameLimitUs = in->frameLimitUs;
        options.useMarkersToOptimize = in->useMarkersToOptimize != 0;
        options.virtualKey = static_cast<uint16_t>(in->virtualKey);
        options.idThread = in->idThread;
        return result(s->slReflexSetOptions(options));
    );
}

int32_t csl_reflex_state(CslSession* s, CslReflexState* out, CslReflexReport* reports, uint32_t capacity) {
    CALL(
        if (!out || (reports && capacity < CSL_REPORT_COUNT)) return CSL_INVALID;
        NEED(kFeatureReflex, slReflexGetState);
        sl::ReflexState state{};
        if (const auto code = result(s->slReflexGetState(state))) return code;
        *out = {state.lowLatencyAvailable, state.latencyReportAvailable, state.statsWindowMessage,
            state.flashIndicatorDriverControlled};
        if (!reports) return 0;
        for (int i = 0; i < CSL_REPORT_COUNT; ++i) {
            const auto& a = state.frameReport[i];
            const auto& b = state.frameReport2[i];
            reports[i] = {a.frameID, a.inputSampleTime, a.simStartTime, a.simEndTime,
                a.renderSubmitStartTime, a.renderSubmitEndTime, a.presentStartTime, a.presentEndTime,
                a.driverStartTime, a.driverEndTime, a.osRenderQueueStartTime, a.osRenderQueueEndTime,
                a.gpuRenderStartTime, a.gpuRenderEndTime, a.gpuActiveRenderTimeUs, a.gpuFrameTimeUs,
                b.cameraConstructedTime, b.crossAdapterCopyTimeUs};
        }
        return 0;
    );
}

int32_t csl_pcl_options(CslSession* s, uint32_t key, uint32_t thread) {
    CALL(
        if (!validKey(key)) return CSL_INVALID;
        NEED(kFeaturePCL, slPCLSetOptions);
        sl::PCLOptions options{};
        options.virtualKey = static_cast<sl::PCLHotKey>(key);
        options.idThread = thread;
        return result(s->slPCLSetOptions(options));
    );
}

int32_t csl_pcl_state(CslSession* s, uint32_t* message) {
    CALL(
        if (!message) return CSL_INVALID;
        NEED(kFeaturePCL, slPCLGetState);
        sl::PCLState state{};
        const auto code = result(s->slPCLGetState(state));
        if (code == 0) *message = state.statsWindowMessage;
        return code;
    );
}

int32_t csl_begin(CslSession* s, uint32_t id, CslFrame* out) {
    CALL(
        if (!out || !s->device) return CSL_INVALID;
        if (s->token && id <= uint32_t(*s->token)) return CSL_TOKEN;
        sl::FrameToken* next{};
        if (const auto code = result(s->slGetNewFrameToken(next, &id))) return code;
        if (!next || uint32_t(*next) != id) return fail(CSL_TOKEN, "slGetNewFrameToken returned a different id");
        s->token = next;
        *out = {next, id};
        return 0;
    );
}

int32_t csl_sleep(CslSession* s, const CslFrame* frame) {
    CALL(
        TOKEN();
        NEED(kFeatureReflex, slReflexSleep);
        return result(s->slReflexSleep(*s->token));
    );
}

int32_t csl_marker(CslSession* s, const CslFrame* frame, uint32_t marker) {
    CALL(
        TOKEN();
        if (marker == 6 || marker >= uint32_t(sl::PCLMarker::eMaximum)) return CSL_INVALID;
        NEED(kFeaturePCL, slPCLSetMarker);
        return result(s->slPCLSetMarker(static_cast<sl::PCLMarker>(marker), *s->token));
    );
}

int32_t csl_camera(CslSession* s, const CslFrame* frame, uint32_t viewport, const CslCamera* in) {
    CALL(
        TOKEN();
        if (!in) return CSL_INVALID;
        NEED(kFeatureReflex, slReflexSetCameraData);
        sl::ReflexCameraData data{};
        std::memcpy(&data.worldToViewMatrix, in->worldToView, sizeof in->worldToView);
        std::memcpy(&data.viewToClipMatrix, in->viewToClip, sizeof in->viewToClip);
        std::memcpy(&data.prevRenderedWorldToViewMatrix, in->prevWorldToView, sizeof in->prevWorldToView);
        std::memcpy(&data.prevRenderedViewToClipMatrix, in->prevViewToClip, sizeof in->prevViewToClip);
        return result(s->slReflexSetCameraData(viewport, *s->token, data));
    );
}

int32_t csl_predicted_camera(CslSession* s, const CslFrame* frame, uint32_t viewport, CslCamera* out) {
    CALL(
        TOKEN();
        if (!out) return CSL_INVALID;
        NEED(kFeatureReflex, slReflexGetPredictedCameraData);
        sl::ReflexPredictedCameraData data{};
        if (const auto code = result(s->slReflexGetPredictedCameraData(viewport, *s->token, data))) return code;
        *out = {};
        std::memcpy(out->worldToView, &data.predictedWorldToViewMatrix, sizeof out->worldToView);
        std::memcpy(out->viewToClip, &data.predictedViewToClipMatrix, sizeof out->viewToClip);
        return 0;
    );
}

int32_t csl_dlss_g_options(CslSession* s, uint32_t viewport, const CslDlssGOptions* in) {
    CALL(
        if (!in || in->mode >= uint32_t(sl::DLSSGMode::eCount) || !in->numFramesToGenerate ||
            (in->flags & ~uint32_t(sl::DLSSGFlags::eAll)) || in->queueParallelismMode > 1 ||
            (s->vulkan && in->mode == uint32_t(sl::DLSSGMode::eDynamic)) ||
            (!s->vulkan && in->queueParallelismMode)) return CSL_INVALID;
        NEED(kFeatureDLSS_G, slDLSSGSetOptions);
        auto options = csl::generation(*in);
        options.onErrorCallback = onPresentationError;
        return result(s->slDLSSGSetOptions(viewport, options));
    );
}

int32_t csl_dlss_g_state(CslSession* s, uint32_t viewport, const CslDlssGOptions* in, CslDlssGState* out) {
    CALL(
        if (!out) return CSL_INVALID;
        NEED(kFeatureDLSS_G, slDLSSGGetState);
        sl::DLSSGState state{};
        const auto options = in ? csl::generation(*in) : sl::DLSSGOptions{};
        if (const auto code = result(s->slDLSSGGetState(viewport, state, in ? &options : nullptr))) return code;
        *out = {state.estimatedVRAMUsageInBytes, uint32_t(state.status), state.minWidthOrHeight,
            state.numFramesActuallyPresented, state.numFramesToGenerateMax, state.bIsVsyncSupportAvailable == sl::eTrue,
            state.inputsProcessingCompletionFence, state.lastPresentInputsProcessingCompletionFenceValue,
            state.bIsDynamicMFGSupported == sl::eTrue, presentationError.exchange(0)};
        return 0;
    );
}

int32_t csl_dlss_options(CslSession* s, uint32_t viewport, const CslDlssOptions* in) {
    CALL(
        if (!in || in->mode >= uint32_t(sl::DLSSMode::eCount)) return CSL_INVALID;
        NEED(kFeatureDLSS, slDLSSSetOptions);
        return result(s->slDLSSSetOptions(viewport, csl::resolution(*in)));
    );
}

int32_t csl_dlss_optimal(CslSession* s, const CslDlssOptions* in, CslDlssSettings* out) {
    CALL(
        if (!in || !out || !in->mode || in->mode >= uint32_t(sl::DLSSMode::eCount)) return CSL_INVALID;
        NEED(kFeatureDLSS, slDLSSGetOptimalSettings);
        sl::DLSSOptimalSettings settings{};
        if (const auto code = result(s->slDLSSGetOptimalSettings(csl::resolution(*in), settings))) return code;
        *out = {settings.optimalRenderWidth, settings.optimalRenderHeight, settings.optimalSharpness,
            settings.renderWidthMin, settings.renderHeightMin, settings.renderWidthMax, settings.renderHeightMax};
        return 0;
    );
}

int32_t csl_dlss_state(CslSession* s, uint32_t viewport, uint64_t* bytes) {
    CALL(
        if (!bytes) return CSL_INVALID;
        NEED(kFeatureDLSS, slDLSSGetState);
        sl::DLSSState state{};
        if (const auto code = result(s->slDLSSGetState(viewport, state))) return code;
        *bytes = state.estimatedVRAMUsageInBytes;
        return 0;
    );
}

int32_t csl_constants(CslSession* s, const CslFrame* frame, uint32_t viewport, const CslConstants* in) {
    CALL(
        TOKEN();
        if (!in) return CSL_INVALID;
        return result(s->slSetConstants(csl::constants(*in), *s->token, viewport));
    );
}

int32_t csl_tag(CslSession* s, const CslFrame* frame, uint32_t viewport, void* command, const CslTag* in, uint32_t count) {
    CALL(
        TOKEN();
        if (!in || !count || count > 16) return CSL_INVALID;
        sl::Resource resources[16]{};
        sl::ResourceTag tags[16]{};
        for (uint32_t i = 0; i < count; ++i) {
            const auto& t = in[i];
            if (t.lifecycle > sl::eValidUntilEvaluate || (t.resource && (!t.width || !t.height ||
                (!command && t.lifecycle == sl::eOnlyValidNow) || (s->vulkan && (!t.view || !t.memory)))))
                return CSL_INVALID;
            tags[i] = csl::tag(t, resources[i]);
        }
        return result(s->slSetTagForFrame(*s->token, viewport, tags, count, command));
    );
}

int32_t csl_evaluate_dlss(CslSession* s, const CslFrame* frame, uint32_t viewport, void* command) {
    CALL(
        TOKEN();
        if (!command) return CSL_INVALID;
        const sl::ViewportHandle handle(viewport);
        const sl::BaseStructure* inputs[] = {&handle};
        return result(s->slEvaluateFeature(sl::kFeatureDLSS, *s->token, inputs, 1, command));
    );
}

int32_t csl_free_resources(CslSession* s, uint32_t viewport, uint32_t feature) {
    CALL(
        if (!s->device || (feature != sl::kFeatureDLSS && feature != sl::kFeatureDLSS_G)) return CSL_INVALID;
        return result(s->slFreeResources(feature, viewport));
    );
}
