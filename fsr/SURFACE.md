# FSR 2.4.0 公開範圍

下表以 [固定來源](UPSTREAM.md) 的 `Kits/FidelityFX` 為基準。Kotlin 套件為 `net.echonolix.caelum.fsr`。生成的 `structs` 和 `enums` 將前綴 `ffx` 改成 `Ffx`，保留原有欄位名稱及原始整數值。`FfxApiHeader` 是四種 descriptor header typedef 共用的型別。`allocate(scope)` 會清零並設定已知的 type 及必要的版本或預設值。

## 核心與後端

| 上游宣告 | Kotlin 入口與所有權 | 驗證 |
| --- | --- | --- |
| `api/include/ffx_api.h` 的 `ffxCreateContext`、`ffxDestroyContext`、`ffxQuery`、`ffxConfigure`、`ffxDispatch` 與對應的 `PfnFfx*` | `runtime.raw` 上的同名方法。`FsrFunctions` 每次載入獨立綁定，指標參數皆為 `ADDRESS`，`ffxReturnCode_t` 的位元完整轉成 `UInt`。`ffxContext` 是 `handles.FfxContext`，傳入的 `ffxContext*` 使用 `FfxContextCell` 或由呼叫者負責的 `MemorySegment` | 原生函式型別靜態斷言、PE 匯出、實際 loader 解析、兩個同名函式表正反載入、高位元錯誤碼、空值和失敗清理 |
| `api/include/ffx_api_loader.h` 的 `ffxFunctions`、`ffxLoadFunctions` | `FsrRuntime.load` 和 `FsrFunctions` 實作同等的動態解析，不把 header-only helper 當成匯出 | 檔案配對、路徑、缺效果 DLL、缺符號 |
| `ffxApiHeader`、`ffxStructType_t`、`FfxApiReturnCodes`、`FfxApiMsgType` | 所有 descriptor 首欄位、`type: ULong`、`pNext`。`FsrException` 保存未識別的原始結果碼 | layout、列舉、非法 tag、重複節點、環與跨後端鏈 |
| `ffxQueryDescGetVersions`、`ffxOverrideVersion`、`ffxQueryGetProviderVersion` | `backend.versions()`、查詢或建立用的 `versionId`、`context.providerVersion`。複製名稱，不保留 SDK 字串 | 先查數量，再同時取 ID 與名稱。已選、未選、非法版本及高位 ID |
| `ffxApiMessage`、`ffxAlloc`、`ffxDealloc`、`ffxAllocationCallbacks` | `FsrMessageCallback`、`FsrAllocator` 與 `FsrCallbackDescriptors`。跨執行緒共用 stub，配置回呼在建立至銷毀期間保留相同位址 | 原生型別、跨執行緒 UTF-16 複製、失敗回傳、例外隔離、禁止回呼重入、配置及釋放配對 |
| `ffxConfigureDescGlobalDebug`、已淘汰的 `ffxConfigureDescGlobalDebug1` | 使用原始 `ffxConfigure(null, header)`。全域狀態由呼叫者管理，必須先解除 callback 才能釋放 stub。一般程式使用每個 context 的 `onMessage` | ABI 與常數。全域診斷模式未宣稱實機通過 |
| `api/include/dx12/ffx_api_dx12.h` 的 `ffxCreateBackendDX12Desc` | `runtime.d3d12(device)`，借用 `ComRef` 或 `ComPtr`，透過 catalog 呼叫 `GetDevice` 和 `GetDesc` | 受控 COM 資源、跨裝置錯誤、原始 inline 對照 |
| `api/include/vk/ffx_api_vk.h` 的 `VkDeviceContext`、`ffxCreateBackendVKDesc` | `runtime.vulkan(device, getDeviceProcAddr)`。保留邏輯裝置、實體裝置和真正的函式位址。建立資訊保留至 context 銷毀 | 原始 ABI、Vulkan inline 對照。`ffxCreateBackendVKDesc_DEPRECATED` 為舊版 3.1.4 相容結構，僅保留原始 view |
| `ffxCreateBackendDX12AllocationCallbacksDesc`、`ffxCreateBackendVKAllocationCallbacksDesc` | 原始鏈擴充、`FsrCallbackDescriptors`。保留 DX12 `PfnFfxResourceAllocatorFunc`、`PfnFfxResourceDeallocatorFunc`、`PfnFfxHeapAllocatorFunc`、`PfnFfxHeapDeallocatorFunc`，分開保留 VK 不同簽名的兩個同名 callback。`FfxApiConstantBufferAllocator` 返回 `FfxApiConstantBufferAllocation` 聚合值 | 原始型別斷言、欄位和 FFM 簽名。VK 資源配置兩個 slot 在原版標成尚未實作，無 managed 調用。自訂 GPU 配置未宣稱實機通過 |

## 選配 Anti-Lag 2

| 上游 | 路徑及生命週期 | 驗證 |
| --- | --- | --- |
| `AMD::AntiLag2DX12::Initialize / Update / DeInitialize` | `FsrAntiLagD3D12`。`caelum_antilag2_abi` 檢查版本，`create / update / destroy` 在 C++ 保存 opaque context，保留 HRESULT 和釋放後的 ULONG。 | SDK 函式與大小、真實橋接符號、空參數、錯誤版本、缺符號 |
| `MarkEndOfFrameRendering / SetFrameGenFrameType` | `markEndOfFrameRendering` → `caelum_antilag2_end` 每幀用官方 `IID_IFfxAntiLag2Data` 傳私有資料並標記提交。FSR 3.1.1 以上代理自行呼叫 `SetFrameGenFrameType`。第一次附加持有一份 COM 參考。`caelum_antilag2_detach` 或 destroy 在 drain 之後移除資料並釋放。 | 原始宣告、錯誤參數。真正 FG 需支援的 AMD 環境 |
| `VK_AMD_anti_lag` | `FsrAntiLagVulkan` 借用既有 Vulkan 綁定。`VkPhysicalDeviceAntiLagFeaturesAMD` 由應用程式協商，`vkAntiLagUpdateAMD` 接收 `VkAntiLagDataAMD` 和 `VkAntiLagPresentationInfoAMD`，回傳 void。 | 原始 header 的 PFN、三種結構和 enum。反例涵蓋縮短 frameIndex、漏 marker、重複、跨執行緒及錯號 |

## 資源和格式

`api/include/ffx_api_types.h` 生成 `FfxApiDimensions2D`、`FfxApiFloatCoords2D`、`FfxApiResource`、`FfxApiResourceDescription`、`FfxApiEffectMemoryUsage`、`FfxApiConstantBufferAllocation` 及 `FfxApiSurfaceFormat`、`FfxApiResourceUsage`、`FfxApiResourceState`、`FfxApiResourceDimension`、`FfxApiResourceFlags`、`FfxApiResourceType`。三個匿名 union 既能直接讀寫 `width/size`、`height/stride`、`depth/alignment`，也有 `unions` 套件中共用同一儲存位置的 `NUnion` view。

| 原始 inline | Kotlin 對應 |
| --- | --- |
| `ffxApiGetSurfaceFormatDX12`、`ffxApiGetResourceDX12` | `FsrResources.surfaceFormatDX12`、`describeDX12` 與 `FsrD3D12Context.image` |
| `ffxApiGetSurfaceFormatVK`、`ffxApiGetSurfaceFormatToGamma`、`ffxApiIsDepthFormat`、`ffxApiIsStencilFormat` | `FsrResources.surfaceFormatVK`、`gammaFormat`、`isDepthFormat`、`isStencilFormat` |
| `ffxApiGetBufferResourceDescriptionVK`、`ffxApiGetImageResourceDescriptionVK`、`ffxApiGetResourceVK` | `FsrResources.describeBufferVK`、`describeImageVK`、`FsrVulkanContext.image`，由 `FsrResource` 將原始 handle、描述和 state 一起交給 dispatch |

ABI 探針逐項對照格式映射與實際 inline 資源描述，涵蓋深度、stencil、陣列、cube、可變格式、buffer 及 1D 至 3D 圖。`FfxApiResource` 的此版定義只有 resource、description、state，沒有另設 subresource 欄位。

## Super Resolution

下列為 `upscalers/include/ffx_upscale.h` 的全部公開 descriptor。backend 代表無 context 查詢。沒有內嵌 device 欄位的全域查詢會串接相應 backend，指定版本時同時串接 `ffxOverrideVersion`。

| 上游宣告 | Kotlin 入口 | 驗證 |
| --- | --- | --- |
| `ffxCreateContextDescUpscale`、`ffxCreateContextDescUpscaleVersion` | `backend.create`，必要節點固定 `FFX_UPSCALER_VERSION`，`FfxApiCreateContextUpscaleFlags` | 版本、兩組最大尺寸、完整 create/destroy 鏈 |
| `ffxQueryDescUpscaleGetUpscaleRatioFromQualityMode`、`ffxQueryDescUpscaleGetRenderResolutionFromQualityMode` | backend 與 context 的 `upscaleRatio`、`renderSize`，`FsrQuality` 覆蓋 `FfxApiUpscaleQualityMode` 5 種模式 | 全域與 context 回寫、override 和錯誤碼 |
| `ffxQueryDescUpscaleGetJitterPhaseCount`、`ffxQueryDescUpscaleGetJitterOffset` | backend 與 context 的 `jitterPhaseCount`、`jitterOffset` | 有號 phase、offset 方向、重用前清零 |
| `ffxQueryDescUpscaleGetResourceRequirements`、`FfxApiQueryResourceIdentifiers` | backend 與 context 的 `resourceRequirements` | 64 位必要和選用遮罩 |
| `ffxQueryDescUpscaleGetGPUMemoryUsage`、`ffxQueryDescUpscaleGetGPUMemoryUsageV2` | `context.gpuMemoryUsage()`、`backend.gpuMemoryUsage(maxRenderSize, maxUpscaleSize, flags, versionId)` | 兩種查詢、64 位總量與可別名用量 |
| `ffxConfigureDescUpscaleKeyValue`、`FfxApiConfigureUpscaleKey` | `context.configure(key, value)` 使用 float 指標，另有 `configure(key, u64, ptr)` | 所有鍵值常數、原始指標與 float 設定 |
| `ffxDispatchDescUpscaleGenerateReactiveMask`、`FfxApiDispatchUpscaleAutoreactiveFlags` | 兩後端的 `generateReactiveMask` 和 `FsrReactiveMask` | 受控 opaque / transparent 雙色彩輸入、尺度、閾值、輸出和旗標 |
| `ffxDispatchDescUpscale`、`FfxApiDispatchFsrUpscaleFlags` | 兩後端的 `dispatch` 和 `FsrFrame`，所有輸入、兩組尺寸、銳化、時間、曝光、reset、相機、單位換算和旗標 | 第二個陣列元素雙向讀寫、單位元組 bool、深度／動態向量／可選遮罩、清空上幀選用資源及原生錯誤 |

**驗證界線**。上述原生對照使用固定標頭、簽章檔與受控 DLL。真實裝置支援和逐幀結果由各次 [demo](../demos/upscaling/) 執行分開記錄。某個 provider 可以對部分查詢回傳不支援。沒有測得的 GPU 選項不可依據 ABI 測試推定可用。

## 選配 Frame Generation

四份原始標頭的全部結構、列舉、描述符標籤與版本值均可透過 `structs`、`enums`、`FfxFrameGenerationConstants.kt` 和 `lib.raw` 使用。包括已淘汰的 Prepare 和 PrepareCameraInfo、`FfxFrameGenerationConfig`、`FfxApiBackbufferTransferFunction`、`FfxApiRect2D`、`VkQueueInfoFFXAPI`、`FfxApiSwapchainFramePacingTuning`。原始入口保留 `ffxReturnCode_t`，管理層在非零時報錯。

| 原始功能 | 管理層及邊界 |
| --- | --- |
| `ffxCreateContextDescFrameGeneration`、Version、Hudless，GetGPUMemoryUsage、V2 | `FsrFrameGeneration` 與 `FsrGenerationBackend` 查支援和配置前用量。`FsrSwapchain.createFrameGeneration`、`FsrFrameGenerator.gpuMemoryUsage`。 |
| `ffxConfigureDescFrameGeneration`、KeyValue、RegisterDistortionFieldResource，PrepareV2、Dispatch | `FsrGenerationFrame`、`prepare`、`configure`、`FsrGenerationCallbacks`。自動 dispatch 使用共享 arena，配對相同 context cell。備用的 `FsrPresentCallback` 取得含 frameID 和 isGeneratedFrame 的借用記錄。PresentPremulAlpha 為原始 pNext view。 |
| DX12 SwapChainForHwnd、New、Wrap、Version | 前兩個由 `FsrD3D12GenerationBackend` 採用一份輸出參考。Wrap 傳入 `IDXGISwapChain4**` 的特殊移交情形保留底層 view，使用時自行管理原始參考。 |
| VK SwapChain、Mode、Version、ReplacementFunctions | `FsrVulkanGenerationBackend`、`FsrVulkanSwapchain`。七個替換 PFN 和 queue submit 均在 `FsrGenerationDescriptors` 有獨立 FFM 簽名。另含 dispatch、present 和 wait callback。 |
| 兩種 swapchain 的 RegisterUiResource、KeyValue、WaitForPresents、GetGPUMemoryUsage | `FsrSwapchain` 的 UI 生命週期、參數、等待和查詢。透過 KeyValue 傳入自訂回呼時，呼叫者負責保持 stub 和目標存活。 |
| 兩種 swapchain 的 InterpolationCommandList、InterpolationTexture、GetGPUMemoryUsageV2 | 原始 view 與 `lib.raw.ffxQuery`，供手動 dispatch 或配置前估算。管理層使用官方建議的自動 dispatch 回呼。 |

## 選配 Ray Regeneration

`denoisers/include/ffx_denoiser.h` 的全部 C 結構與列舉都可透過原始入口使用。`FfxApiFloat4`、`FfxApiMatrix4x4.rows[4]`、`FfxApiFloatCoords3D`、`FfxApiFloatBounds` 和 `FfxApiDenoiserSignal` 以原始排列嵌入。已淘汰的 `FFX_DENOISER_DISPATCH_NON_GAMMA_ALBEDO` 由 `enums/DenoiserAliases.kt` 提供型別化別名，數值 2 讀回正式名稱 `FFX_DENOISER_DISPATCH_NON_ENCODED_ALBEDO`。

| 原始功能 | 管理層及驗證 |
| --- | --- |
| `ffxCreateContextDescDenoiser`、GetVersions、OverrideVersion、GetProviderVersion | `FsrDenoiserBackend.createIndirectSpecular` 內建版本與 D3D12 backend 節點。測試零個 provider、無效版本、建立失敗及建立後版本核對失敗的清理。 |
| GetGPUMemoryUsage、GetDefaultKeyValue、ConfigureKeyValue | `gpuMemoryUsage` 支援建立前後查詢。`defaultValue` 和 `configure` 對應六項 float，`defaultDebugDepthBounds` 和 `configureDebugDepthBounds` 對應一組有上下限的記錄。 |
| `ffxDispatchDescDenoiser`、IndirectSpecular | `FsrDenoiserFrame` 和 `FsrDenoiserContext.dispatch`。原生見證核對全部 G-buffer 指標、16 個浮點數矩陣的行排列、幀號、重設、albedo 旗標、訊號與輸出。反例包含縮短矩陣、錯誤裝置、非 UAV 輸出、讀寫別名、遺失欄位和無號錯誤碼。 |
| DebugView、AmbientOcclusion、DirectDiffuse、DirectSpecular、DominantLight、IndirectDiffuse、SpecularOcclusion | 原始 descriptor view、列舉及 `lib.raw` 入口，限 ABI 驗證。未宣稱額外訊號、棋盤採樣、Vulkan 或畫質驗證。 |

Xbox 和 C++ convenience wrapper 不在公開範圍內。
