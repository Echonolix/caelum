#pragma once

#define _WINDOWS
#define NOMINMAX
#include <cstdint>
#include <cstddef>
#include <type_traits>
#include <cstdio>
#include <cstring>
#include <windows.h>
#include <d3d12.h>
#ifndef CAELUM_DENOISER
#include <vulkan/vulkan.h>
#endif
#include "api/include/ffx_api_loader.h"
#ifdef CAELUM_FG
#include "framegeneration/include/ffx_framegeneration.h"
#elif defined(CAELUM_DENOISER)
#include "denoisers/include/ffx_denoiser.h"
#else
#include "upscalers/include/ffx_upscale.h"
#endif
#include "api/include/dx12/ffx_api_dx12.h"

#ifndef CAELUM_DENOISER
// AMD uses incompatible allocator typedefs with the same name in the two
// extension headers. Rename only the VK tokens, with no change to either ABI.
#define PfnFfxResourceAllocatorFunc PfnFfxResourceAllocatorFuncVK
#define PfnFfxResourceDeallocatorFunc PfnFfxResourceDeallocatorFuncVK
#include "api/include/vk/ffx_api_vk.h"
#undef PfnFfxResourceAllocatorFunc
#undef PfnFfxResourceDeallocatorFunc
#endif

#ifdef CAELUM_FG
#include "framegeneration/include/dx12/ffx_api_framegeneration_dx12.h"
// These two enumerators are otherwise redefined in the same C++ translation unit.
#define FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK_VK
#define FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING_VK
#include "framegeneration/include/vk/ffx_api_framegeneration_vk.h"
#undef FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_WAITCALLBACK
#undef FFX_API_CONFIGURE_FG_SWAPCHAIN_KEY_FRAMEPACINGTUNING
#endif
