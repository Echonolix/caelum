#define NOMINMAX
#include <windows.h>
#include <xell/xell.h>
#include <xell/xell_d3d12.h>

#ifndef CAELUM_XESS_AST
using ProbeResult = xell_result_t;
using Version = xell_version_t;
using VersionFunction = decltype(&xellGetVersion);
constexpr auto versionSymbol = "xellGetVersion";
#include "abi_common.hpp"

static_assert(std::is_same_v<xell_app_log_callback_t, void (*)(const char*, xell_logging_level_t)>);
static_assert(sizeof(xell_sleep_params_t) == 8);

template<class T>
constexpr const char* fieldType() {
    if constexpr (std::is_same_v<T, uint16_t>) return "uint16_t";
    if constexpr (std::is_same_v<T, uint32_t>) return "uint32_t";
    if constexpr (std::is_same_v<T, uint64_t>) return "uint64_t";
    return nullptr;
}

void symbols() {
    using Context = xell_context_handle_t;
    SYMBOL(xellDestroyContext, Context);
    SYMBOL(xellSetSleepMode, Context, const xell_sleep_params_t*);
    SYMBOL(xellGetSleepMode, Context, xell_sleep_params_t*);
    SYMBOL(xellSleep, Context, uint32_t);
    SYMBOL(xellAddMarkerData, Context, uint32_t, xell_latency_marker_type_t);
    SYMBOL(xellGetVersion, xell_version_t*);
    SYMBOL(xellSetLoggingCallback, Context, xell_logging_level_t, xell_app_log_callback_t);
    SYMBOL(xellGetFramesReports, Context, xell_frame_report_t*);
    SYMBOL(xellD3D12CreateContext, ID3D12Device*, Context*);
}

void constants() {
    ENUM(xell_result_t);
    ENUM(xell_latency_marker_type_t);
    ENUM(xell_logging_level_t);
    VALUE(XELL_RESULT_SUCCESS);
    VALUE(XELL_RESULT_ERROR_UNSUPPORTED_DEVICE);
    VALUE(XELL_RESULT_ERROR_UNSUPPORTED_DRIVER);
    VALUE(XELL_RESULT_ERROR_UNINITIALIZED);
    VALUE(XELL_RESULT_ERROR_INVALID_ARGUMENT);
    VALUE(XELL_RESULT_ERROR_DEVICE);
    VALUE(XELL_RESULT_ERROR_NOT_IMPLEMENTED);
    VALUE(XELL_RESULT_ERROR_INVALID_CONTEXT);
    VALUE(XELL_RESULT_ERROR_UNSUPPORTED);
    VALUE(XELL_RESULT_ERROR_UNKNOWN);
    VALUE(XELL_SIMULATION_START);
    VALUE(XELL_SIMULATION_END);
    VALUE(XELL_RENDERSUBMIT_START);
    VALUE(XELL_RENDERSUBMIT_END);
    VALUE(XELL_PRESENT_START);
    VALUE(XELL_PRESENT_END);
    VALUE(XELL_INPUT_SAMPLE);
    VALUE(XELL_MARKER_COUNT);
    VALUE(XELL_LOGGING_LEVEL_DEBUG);
    VALUE(XELL_LOGGING_LEVEL_INFO);
    VALUE(XELL_LOGGING_LEVEL_WARNING);
    VALUE(XELL_LOGGING_LEVEL_ERROR);
}

// offsetof cannot address a C++ bitfield. Inspect each independent native assignment.
uint32_t bits(uint32_t mode, uint32_t boost, uint32_t reserved) {
    xell_sleep_params_t p{};
    p.bLowLatencyMode = mode;
    p.bLowLatencyBoost = boost;
    p.reserved = reserved;
    uint32_t value;
    std::memcpy(&value, reinterpret_cast<unsigned char*>(&p) + sizeof(uint32_t), sizeof(value));
    return value;
}

bool layouts(FILE* file, bool verify) {
    if (bits(1, 0, 0) != 1 || bits(0, 1, 0) != 2 || bits(0, 0, 0x3fffffffu) != 0xfffffffcu) return false;
    RECORD(xell_version_t, F(major); F(minor); F(patch); F(reserved););
    RECORD(xell_sleep_params_t,
        F(minimumIntervalUs);
        uint32_t x, y;
        field("modeBits", sizeof(uint32_t), x, y, index++);
        a.bLowLatencyMode = x & 1;
        a.bLowLatencyBoost = (x >> 1) & 1;
        a.reserved = x >> 2;
        b.bLowLatencyMode = y & 1;
        b.bLowLatencyBoost = (y >> 1) & 1;
        b.reserved = y >> 2;);
    RECORD(xell_frame_report_t,
        F(m_frame_id); F(m_sim_start_ts); F(m_sim_end_ts); F(m_render_submit_start_ts);
        F(m_render_submit_end_ts); F(m_present_start_ts); F(m_present_end_ts);
        F(reserved1); F(reserved2); F(reserved3); F(reserved4); F(reserved5););
    return !verify || std::fgetc(file) == EOF;
}
#endif
