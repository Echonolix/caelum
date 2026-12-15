# Intel XeSS SDK surface

This inventory covers Intel v3.0.2 on Windows x64. The authoritative header
links, hashes and probe procedure are in [UPSTREAM.md](UPSTREAM.md).
Each SR function listed below is a same-named, direct C downcall on
`XessRuntime.raw`. `XessFunction` describes its FFM signature and
`XessRaw` binds the address in the selected runtime. Every entry passes
through an actual FFM stub in CPU tests. The native gate independently
compares the C declarations, generated layouts, descriptors and DLL exports.
Real device verification belongs to the two graphics demos. A successful
symbol lookup alone does not verify a feature on hardware.

## Common declarations in xess.h

| C function | Managed entry | Ownership and result |
| --- | --- | --- |
| `xessGetVersion` | `XessRuntime.version` | Copies the SR version, including the reserved word. Compared with a native call. |
| `xessGetIntelXeFXVersion` | `XessContext.intelXeFXVersion` | Copies the selected Intel implementation version. Zero is expected on other hardware. |
| `xessGetProperties` | `properties` | Copies the descriptor count and both unsigned 64-bit heap sizes for an output extent. |
| `xessGetInputResolution` | `inputResolution` | Compatibility query for a single input extent. |
| `xessGetOptimalInputResolution` | `optimalInputResolution` | Copies optimal, minimum and maximum sizes for the requested quality. |
| `xessGetJitterScale` | `jitterScale` | Copies two floats. |
| `xessGetVelocityScale` | `velocityScale` | Copies two floats. |
| `xessSetJitterScale` | `setJitterScale` | Supplies separate X and Y multipliers. |
| `xessSetVelocityScale` | `setVelocityScale` | Supplies separate X and Y multipliers. |
| `xessGetExposureMultiplier` | `exposureMultiplier` | Copies the multiplier. |
| `xessSetExposureMultiplier` | `setExposureMultiplier` | Supplies the multiplier. |
| `xessGetMaxResponsiveMaskValue` | `maxResponsiveMaskValue` | Copies the mask clamp. |
| `xessSetMaxResponsiveMaskValue` | `setMaxResponsiveMaskValue` | Accepts a value in [0, 1]. |
| `xessSetLoggingCallback` | `setLoggingCallback` | Shared upcall stub retained until destruction. Copies UTF-8 and reports listener failures on the owner thread. |
| `xessIsOptimalDriver` | `isOptimalDriver` | Maps only `WARNING_OLD_DRIVER` to false. Other nonzero statuses throw. |
| `xessForceLegacyScaleFactors` | `forceLegacyScaleFactors` | Compatibility with pre-1.3 ratios. Query dimensions again and reinitialize to apply. |
| `xessGetPipelineBuildStatus` | `pipelinesReady` | Between build and init, only `ERROR_OPERATION_IN_PROGRESS` maps to false. |
| `xessDestroyContext` | `close` | Releases the owned context after GPU completion. A failed destroy keeps the runtime pinned. |

## D3D12 declarations in xess_d3d12.h

| C function | Managed entry | Ownership and result |
| --- | --- | --- |
| `xessD3D12CreateContext` | `XessRuntime.createD3D12Context` | Borrows `ID3D12Device`. Takes ownership only after success with a non-null out pointer. |
| `xessD3D12BuildPipelines` | `XessD3D12Context.buildPipelines` | Borrows an optional pipeline library. The same library and flags are required at init. |
| `xessD3D12Init` | `initialize` | Supports internal or borrowed default buffer and texture heaps, byte offsets, node masks and a pipeline library. |
| `xessD3D12GetInitParams` | `initParams` | Copies all values to `XessSettings`. Address snapshots do not add references. |
| `xessD3D12Execute` | `execute` | Borrows a recording command list, textures and optional external shader-visible descriptor heap. Its offset is in bytes. |

The managed adapter checks the interface lineage in the DirectX catalog and
compares `IUnknown` identities obtained with `QueryInterface` and `GetDevice`.
The temporary references are released. Each occupied COM role caches one
validated wrapper. An owned `ComPtr` is locked through the complete native
submission. Borrowed wrappers require the caller to keep the original objects
alive. GPU references must remain valid through the corresponding fence.

## Vulkan declarations in xess_vk.h

| C function | Managed entry | Ownership and result |
| --- | --- | --- |
| `xessVKGetRequiredInstanceExtensions` | `XessRuntime.vulkanInstanceRequirements` | Copies minimum API and SDK-owned extension names before instance creation. Exercised with the real DLL in the ABI gate. |
| `xessVKGetRequiredDeviceExtensions` | `vulkanDeviceExtensions` | Copies names for the selected instance and physical device. |
| `xessVKGetRequiredDeviceFeatures` | `vulkanDeviceFeatures` | Patches a writable chain and returns the actual head. XeSS owns the nodes it adds. |
| `xessVKCreateContext` | `createVulkanContext` | Borrows a Caelum device, its physical device and instance. Owns only the returned context. |
| `xessVKBuildPipelines` | `XessVulkanContext.buildPipelines` | Borrows an optional pipeline cache. The same cache and flags are required at init. |
| `xessVKInit` | `initialize` | Borrows optional device memory and cache. Preserves offsets and node masks. |
| `xessVKGetInitParams` | `initParams` | Copies all values to `XessSettings` with non-owning handle bits. |
| `xessVKExecute` | `execute` | Borrows the recording command buffer and typed images until completion. Checks device provenance and texture regions. |

## Types, flags and scope

| Native declaration | Kotlin representation |
| --- | --- |
| `xess_context_handle_t` | Opaque pointer, represented by an `ADDRESS` segment in direct calls. Managed contexts own the handle. |
| `xess_version_t` | Generated `XessVersionInfo` with four unsigned 16-bit words, copied to `XessVersion`. |
| `xess_2d_t` and `xess_coord_t` | Generated `Xess2D`, represented by `XessResolution` and `XessCoordinate` on the managed surface. |
| `xess_properties_t` | Generated `XessPropertiesInfo` and immutable `XessProperties`. |
| `xess_quality_settings_t` | `XessQuality`, seven explicit values. The `XESS_QUALITY_SETTING_` prefix is omitted. |
| `xess_init_flags_t` | `XessInitFlag`, all ten values without `XESS_INIT_FLAG_`. Combine `.value` bits into an `Int`. |
| `xess_result_t` | `XessResult`, all 16 named values without `XESS_RESULT_`. Raw return values always remain signed `Int`, including unknown codes. |
| `xess_logging_level_t` | `XessLogLevel`, all four values without `XESS_LOGGING_LEVEL_`. |
| `xess_app_log_callback_t` | `XessRaw.LOG_CALLBACK_DESCRIPTOR` for `void(const char*, xess_logging_level_t)`. |
| `xess_d3d12_init_params_t`, `xess_d3d12_execute_params_t` | Generated `XessD3D12InitParams` and `XessD3D12ExecuteParams`. |
| `xess_vk_init_params_t`, `xess_vk_execute_params_t` | Generated `XessVkInitParams` and `XessVkExecuteParams`. |
| `xess_vk_image_view_info`, `VkImageSubresourceRange` | Generated `XessVkImageViewInfo` and `XessVkSubresourceRange`. The managed `XessVulkanImage` uses Caelum `VkImage`, `VkImageView` and `VkFormat`. |
| `VkFormat` and 64-bit Vulkan handles | Checked 32-bit enum bits in the projection and pointer-sized handle fields. |
| `ID3D12Resource`, `ID3D12DescriptorHeap`, `ID3D12Heap` and `ID3D12PipelineLibrary` | Opaque pointer tags. Use `ComPtr` or `ComRef` at the managed boundary. |

Both backends preserve the output size, creation and visibility masks,
optional heap offsets, quality and init flags. Frame parameters include
low- or high-resolution motion, depth, exposure value or texture, responsive
pixel mask, jitter, a 32-bit reset flag, all five base coordinates and the
reserved coordinate. The managed adapter zeroes reserved storage and absent
optional fields on each call. The other init flags cover inverted depth,
NDC velocity, LDR color, jittered motion and automatic exposure. External
descriptor heaps apply only to D3D12.

`XESS_PACK_B` and `XESS_PACK_E` set and restore the eight-byte maximum
alignment. `XESS_API`, `XESS_SHARED_LIB` and `XESS_EXPORT_API` control linkage,
and `XESS_TYPES_ONLY` controls declaration visibility. They provide no callable
exports. The selected headers contain no additional inline SR entry points.
Opaque tags carry pointer type information only and have no allocatable public
native layout. D3D11, dump and profiling headers, debug extensions and
dispatcher internals are outside the inventory. Generated records never
search the SDK's global symbol namespace.

## XeLL for D3D12

`XellRuntime.raw` and `XellFunction` cover the nine exports in `xell.h` and
`xell_d3d12.h`. The raw status is a signed integer. Managed failures throw
`XellException`. The `xell_context_handle_t` is opaque and owned.

| C function | Managed entry | Ownership and result |
| --- | --- | --- |
| `xellGetVersion` | `XellRuntime.version` | Four unsigned words copied to `XessVersion`. |
| `xellD3D12CreateContext` | `createD3D12Context` | Borrows the device. Adopts a successful, non-null context only. |
| `xellSetSleepMode` | `setSleepMode` | Writes microseconds and mode bits. Boost is reserved. |
| `xellGetSleepMode` | `sleepMode` | Copies the configured policy into `XellSleepMode`. |
| `xellSleep` | `sleep` | Uses the next frame ID before input. Accepts uint32 wraparound. |
| `xellAddMarkerData` | `marker` | Preserves frame ID and `XellMarker`. Checks start/end pairs and optional input sampling. |
| `xellGetFramesReports` | `frameReports` | Copies a 64-element history into `XellFrameReport` values. |
| `xellSetLoggingCallback` | `setLoggingCallback` | Retains a two-argument upcall through native destruction. |
| `xellDestroyContext` | `close` | Refuses destruction while connected to XeSS-FG. |

`XellSleepParams` groups the three native bitfields into a single
`modeBits` word. The native probe checks low latency at bit 0, boost at bit
1 and the reserved mask at bits 2 through 31. `XellFrameReportInfo` includes
all five reserved words. `XellResult` and `XellMarker` retain the named
values. `XellLogLevel` aliases the four shared severity levels, and
`XellRaw.LOG_CALLBACK_DESCRIPTOR` describes `void(const char*, level)`.

## XeSS Frame Generation for D3D12

`XefgRuntime.raw` and `XefgFunction` cover all 23 exports from
`xefg_swapchain.h` and `xefg_swapchain_d3d12.h`. The managed path throws
`XefgException` on negative results, except while polling a pending pipeline
build. Read positive warnings from the returned status or value object.

| C function | Managed entry | Ownership and result |
| --- | --- | --- |
| `xefgSwapChainGetVersion` | `XefgRuntime.version` | Copies all four version words. |
| `xefgSwapChainD3D12CreateContext` | `createD3D12Context` | Borrows the device, owns the opaque handle and retains `creationStatus`. |
| `xefgSwapChainSetLoggingCallback` | `setLoggingCallback` | Raw three-argument callback includes user data. Managed listeners capture state and use null user data. |
| `xefgSwapChainSetLatencyReduction` | `setLatencyReduction` | Borrows an active XeLL context from the same device through destruction. |
| `xefgSwapChainGetProperties` | `properties()` | Only the interpolation limit is meaningful before initialization. |
| `xefgSwapChainD3D12GetProperties` | `properties(width, height, format, options)` | Copies the extended allocation requirements. |
| `xefgSwapChainD3D12BuildPipelines` | `buildPipelines` | Borrows the pipeline library. Uses a `uint8_t` blocking argument. |
| `xefgSwapChainGetPipelineBuildStatus` | `pipelinesReady` | Maps operation in progress to false. |
| `xefgSwapChainD3D12InitFromSwapChainDesc` | `initializeFromDescription` | Borrows HWND, DXGI descriptors, queue and factory. |
| `xefgSwapChainD3D12InitFromSwapChain` | `initializeFromSwapChain` | Transfers a detached application swap chain. |
| `xefgSwapChainD3D12GetSwapChainPtr` | `swapChain` | Passes REFIID by address. Adopts one owned proxy reference after success. |
| `xefgSwapChainD3D12GetInitializationParameters` | `initParams` | Copies `XefgSettings` with non-owning address snapshots. |
| `xefgSwapChainSetEnabled` | `setEnabled` | Requires enabled XeLL for interpolation. Preserves pass-through operation. |
| `xefgSwapChainSetSceneChangeThreshold` | `setSceneChangeThreshold` | Accepts a float in [0, 1]. |
| `xefgSwapChainSetNumInterpolatedFrames` | `setNumInterpolatedFrames` | Checks the configured limit. Non-argument errors disable interpolation. |
| `xefgSwapChainSetUiCompositionState` | `setUiCompositionEnabled` | Enables or disables composition using the selected UI mode. |
| `xefgSwapChainD3D12TagFrameResource` | `tagFrameResource` | Borrows the texture and optional list, preserves origin, size, validity and incoming state. |
| `xefgSwapChainTagFrameConstants` | `tagFrameConstants` | Copies two matrices, jitter, motion scale, reset and frame time into context storage. |
| `xefgSwapChainD3D12SetDescriptorHeap` | `setDescriptorHeap` | Borrows the descriptor heap and supplies a byte offset before Present. |
| `xefgSwapChainD3D12UpdateExternalHeapOnResize` | `updateExternalHeapOnResize` | Stages borrowed heaps and unsigned 64-bit offsets before resizing. |
| `xefgSwapChainSetPresentId` | `setPresentId` | Matches XeLL's active present pair and checks required tags when enabled. |
| `xefgSwapChainGetLastPresentStatus` | `lastPresentStatus` | Preserves query status, raw FG result, frame count and enabled state. |
| `xefgSwapChainDestroy` | `close` | Disables interpolation first. Failed destruction keeps XeLL pinned for a retry. |

Generated `XefgD3D12InitParams`, `XefgD3D12ResourceData`,
`XefgFrameConstantData`, `XefgPropertiesInfo` and `XefgPresentStatusInfo`
retain all fields. Version and 2D records reuse `XessVersionInfo` and
`Xess2D` after independent ABI checks. `XefgInitFlag`, `XefgResourceType`,
`XefgResourceValidity`, `XefgUiMode`, `XefgUiCompositionState` and `XefgResult`
retain all values, including sentinels. `XefgLogLevel` shares the SR log
levels. `XefgRaw.LOG_CALLBACK_DESCRIPTOR` includes the user pointer.
`XefgRaw.USE_MAX_SUPPORTED_INTERPOLATED_FRAMES` exposes the SDK's sentinel.
