#include "caelum_antilag2.h"
#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <ffx_antilag2_dx12.h>
#include <memory>

namespace al = AMD::AntiLag2DX12;

// AntiLag2-SDK v2.0.0a README, "FSR 3 Frame Generation Support".
// The swapchain copies the record, not its pointee, at each SetPrivateData.
static constexpr GUID antiLagData = {0x5083ae5b, 0x8070, 0x4fca, {0x8e, 0xe5, 0x35, 0x82, 0xdd, 0x36, 0x7d, 0x13}};
struct AntiLag2Data {
    al::Context* context;
    bool enabled;
};
static_assert(sizeof(AntiLag2Data) == 16 && offsetof(AntiLag2Data, enabled) == 8);

struct CaelumAntiLag2 {
    al::Context sdk{};
    IDXGISwapChain* attached = nullptr;
};

uint32_t caelum_antilag2_abi() noexcept { return 1; }

int32_t caelum_antilag2_create(void* device, CaelumAntiLag2** output) noexcept {
    if (!output) return E_POINTER;
    *output = nullptr;
    if (!device) return E_INVALIDARG;
    try {
        auto state = std::make_unique<CaelumAntiLag2>();
        const HRESULT result = al::Initialize(&state->sdk, static_cast<ID3D12Device*>(device));
        if (result != S_OK) return result;
        if (!state->sdk.m_pAntiLagAPI) return E_NOINTERFACE;
        *output = state.release();
        return S_OK;
    } catch (const std::bad_alloc&) { return E_OUTOFMEMORY; }
      catch (...) { return E_UNEXPECTED; }
}

int32_t caelum_antilag2_update(CaelumAntiLag2* context, uint32_t enabled, uint32_t max_fps) noexcept {
    if (!context || enabled > 1) return E_INVALIDARG;
    try { return al::Update(&context->sdk, enabled != 0, max_fps); }
    catch (...) { return E_UNEXPECTED; }
}

int32_t caelum_antilag2_end(CaelumAntiLag2* context, void* swapchain) noexcept {
    if (!context || !swapchain) return E_INVALIDARG;
    auto* chain = static_cast<IDXGISwapChain*>(swapchain);
    if (context->attached && context->attached != chain) return E_INVALIDARG;
    try {
        const AntiLag2Data data{&context->sdk, context->sdk.m_enabled};
        const HRESULT result = chain->SetPrivateData(antiLagData, sizeof(data), &data);
        if (FAILED(result)) return result;
        if (!context->attached) {
            chain->AddRef();
            context->attached = chain;
        }
        return al::MarkEndOfFrameRendering(&context->sdk);
    } catch (...) { return E_UNEXPECTED; }
}

int32_t caelum_antilag2_detach(CaelumAntiLag2* context) noexcept {
    if (!context) return E_INVALIDARG;
    if (!context->attached) return S_OK;
    try {
        const HRESULT result = context->attached->SetPrivateData(antiLagData, 0, nullptr);
        // S_FALSE means that the data was already absent.
        if (FAILED(result)) return result;
        context->attached->Release();
        context->attached = nullptr;
        return S_OK;
    } catch (...) { return E_UNEXPECTED; }
}

int32_t caelum_antilag2_destroy(CaelumAntiLag2* context, uint32_t* ref_count) noexcept {
    if (!context || !ref_count) return E_INVALIDARG;
    const int32_t result = caelum_antilag2_detach(context);
    if (result != S_OK) return result;
    try {
        *ref_count = al::DeInitialize(&context->sdk);
        delete context;
        return S_OK;
    } catch (...) { return E_UNEXPECTED; }
}
