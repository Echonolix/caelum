#pragma once
#include <stdint.h>

#ifdef __cplusplus
#define CAELUM_NOEXCEPT noexcept
extern "C" {
#else
#define CAELUM_NOEXCEPT
#endif

typedef struct CaelumAntiLag2 CaelumAntiLag2;
__declspec(dllexport) uint32_t caelum_antilag2_abi(void) CAELUM_NOEXCEPT;
__declspec(dllexport) int32_t caelum_antilag2_create(void* device, CaelumAntiLag2** output) CAELUM_NOEXCEPT;
__declspec(dllexport) int32_t caelum_antilag2_update(CaelumAntiLag2* context, uint32_t enabled, uint32_t max_fps) CAELUM_NOEXCEPT;
__declspec(dllexport) int32_t caelum_antilag2_end(CaelumAntiLag2* context, void* swapchain) CAELUM_NOEXCEPT;
__declspec(dllexport) int32_t caelum_antilag2_detach(CaelumAntiLag2* context) CAELUM_NOEXCEPT;
__declspec(dllexport) int32_t caelum_antilag2_destroy(CaelumAntiLag2* context, uint32_t* ref_count) CAELUM_NOEXCEPT;

#ifdef __cplusplus
}
#endif
#undef CAELUM_NOEXCEPT
