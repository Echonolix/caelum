# DLSS SR 與 Ray Reconstruction 綁定範圍

Kotlin package 為 `net.echonolix.caelum.dlss`。固定 [NVIDIA DLSS v310.9.16](https://github.com/NVIDIA/DLSS/tree/9981c6350dc58c0ce21f024fd65e31e851c31689/include)，
以 [自有 C ABI](include/caelum_dlss_ngx.h) 匯出 [C++ 實作](src/main/cpp/caelum_dlss_ngx.cpp) 中的 24 個 `cdl_*` 入口。
以下 `D3D12_*` 和 `VULKAN_*` 表示加上 `NVSDK_NGX_` 前綴的正式入口。
[DlssRaw](src/main/kotlin/net/echonolix/caelum/dlss/DlssRaw.kt) 專用的 `SymbolLookup.libraryLookup` 函式表只解析該橋接 DLL。
NGX 的參數虛擬方法和 `NGX_*` inline helpers 在 C++ 端編譯。

| Kotlin 入口 | C 匯出 | 來源、行為與所有權 |
| --- | --- | --- |
| `DlssRuntime.load`、`raw.abiVersion/sdkVersion/ngxVersion` | `cdl_abi_version`、`cdl_sdk_version`、`cdl_ngx_version` | 必須依序符合 ABI 2、release `0x01360910` 和 `NVSDK_NGX_Version_API` 的 `0x15`。成功後綁定完整雙後端表。 |
| `raw.lastError()`、`DlssException` | `cdl_last_error` | 本執行緒下一次呼叫前複製 UTF-8。低 32 位保留 NGX result，高 32 位為獨立 bridge error。C++ 例外在匯出邊界轉為 `EXCEPTION`。 |
| `vulkanInstanceExtensions`、`vulkanDeviceExtensions` | `cdl_vk_instance_extensions`、`cdl_vk_device_extensions` | [Vulkan discovery](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_vk.h) 的 `VULKAN_GetFeatureInstanceExtensionRequirements`、`VULKAN_GetFeatureDeviceExtensionRequirements`。先查數量，再將名稱拷貝到呼叫端的 256-byte slots。回傳獨立 Kotlin 字串。 |
| `d3d12Requirements`、`vulkanRequirements` | `cdl_d3d12_requirements`、`cdl_vk_requirements` | [D3D12](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx.h) 與 [Vulkan](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_vk.h) 的 `GetFeatureRequirements`。讀取完整 support mask、最低硬體與 OS 版本。 |
| `createD3D12Session`、`createVulkanSession` | `cdl_init_d3d12`、`cdl_init_vk` | 各後端 `Init_with_ProjectID`，有核發 ID 則走 `Init`。`DlssProject` 轉成 `CUSTOM` engine、UTF-8 識別資料和 Windows UTF-16 路徑，session 保留原生副本。Vulkan 保留 instance、physical device、device 及 GIPA/GDPA 的對應關係。 |
| `session.capabilities` | `cdl_get_capabilities`、`cdl_read_capabilities` | 各後端 `GetCapabilityParameters` 傳回需銷毀的 capability table。依 `DlssProject.feature` 選擇 `SuperSampling` 或 `SuperSamplingDenoising` 系列的 `Available`、`NeedsUpdatedDriver`、`MinDriverVersionMajor/Minor`、`FeatureInitResult`，保留各選用鍵的查詢結果。 |
| `session.optimalSettings`、`session.stats` | `cdl_optimal`、`cdl_stats` | [共用 helper](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_helpers.h) 的 `NGX_DLSS_GET_OPTIMAL_SETTINGS` 和 `NGX_DLSS_GET_STATS_2`，RR 另走 `NGX_DLSSD_GET_OPTIMAL_SETTINGS` 和 `NGX_DLSSD_GET_STATS_2`。含動態上下限、VRAM bytes、optimization level、dev branch。僅從 capability table 呼叫 SDK 提供的 callback。 |
| `session.createFeature` | `cdl_allocate`、`cdl_create_d3d12`、`cdl_create_vk` | 各後端 `AllocateParameters` 建立獨立可寫 table。`NGX_D3D12_CREATE_DLSS_EXT` 或 `NGX_VULKAN_CREATE_DLSS_EXT1` 針對借用的命令建立 `SuperSampling`，Vulkan 明傳 VkDevice。 |
| `DlssD3D12Feature.evaluate`、`DlssVulkanFeature.evaluate` | `cdl_evaluate_d3d12`、`cdl_evaluate_vk` | [D3D12 helper](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_helpers_d3d.h) 的 `NGX_D3D12_EVALUATE_DLSS_EXT` 與 [Vulkan helper](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_helpers_vk.h) 的 `NGX_VULKAN_EVALUATE_DLSS_EXT`。呼叫端負責 barrier、提交及 fence。 |
| `session.createRayReconstructionFeature` | `cdl_allocate`、`cdl_create_d3d12`、`cdl_create_vk` | 指定 `RayReconstruction` 專用 session 與獨立參數表，走 `NGX_D3D12_CREATE_DLSSD_EXT` 或 `NGX_VULKAN_CREATE_DLSSD_EXT1`。以 DLUnified 建立，選 packed/unpacked roughness、HW/linear depth。 |
| `DlssdD3D12Feature.evaluate`、`DlssdVulkanFeature.evaluate` | `cdl_evaluate_dlssd_d3d12`、`cdl_evaluate_dlssd_vk` | [D3D12 RR helper](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_helpers_dlssd_d3d.h) 的 `NGX_D3D12_EVALUATE_DLSSD_EXT` 與 [Vulkan RR helper](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_helpers_dlssd_vk.h) 的 `NGX_VULKAN_EVALUATE_DLSSD_EXT`。 |
| `feature.close`、`session.close` | `cdl_release`、`cdl_destroy`、`cdl_shutdown` | 等待 GPU 後依 `ReleaseFeature`、每個已取得 table 的 `DestroyParameters`、有效 device 的 `Shutdown1` 釋放。已通過 owner 驗證的 release 呼叫即消耗該所有權，清理錯誤不重試。 |

## 參數與 ABI

[structs](include/caelum_dlss_ngx.h) 的 `Cdl*` 是自有搬運結構，與 NGX 物件分離。
使用 `allocate(scope) { … }` 清零 reserved 與 padding 並填預設，底層 `malloc` 未初始化。
[raw handle](src/main/kotlin/net/echonolix/caelum/dlss/handles/DlssHandles.kt) 分開 session、parameters 及 feature 型別。
每個 downcall 的 C pointer 都使用 `ADDRESS`。struct 內的 address 欄位由 Caelum 以 64 位 `NPointer` 表示。所有回傳碼及遮罩都保留原始位元。

| 結構 | Windows x64 大小／對齊，bytes | 對應內容 |
| --- | --- | --- |
| `CdlProject`、`CdlExtensions`、`CdlRequirements` | 48/8、16/8、264/4 | [Discovery / identifier / requirements](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_defs.h)。應用資料及 feature 目錄、功能 ID 1 或 13、應用 ID 選擇、可寫 extension buffer、最低 OS 字串含結尾零。 |
| `CdlVkDevice` | 40/8 | Vulkan 三個物件和兩個函式位址均為指標。 |
| `CdlCapabilities`、`CdlSettings`、`CdlStats` | 36/4、40/4、16/8 | driver 欄位與查詢狀態、輸出與 optimal/min/max 尺寸、已棄用的 sharpness 值、64 位 VRAM 統計。 |
| `CdlCreate` | 40/4 | [NVSDK_NGX_DLSS_Create_Params](https://github.com/NVIDIA/DLSS/blob/v310.9.16/include/nvsdk_ngx_params.h) 的 render/target 尺寸、quality、feature flags、output subrect bool。另含 create helper 的 creation/visibility node masks 和該品質 preset，RR 的兩個布林值佔用尾端兩個 bytes。 |
| `CdlFrame` | 92/4 | render subrect、jitter、reset、motion scale、pre-exposure、exposure scale、frame time、indicator X/Y、color/depth/motion/translucency/bias/output subrect 起點。保留 sharpness 和 transparency 欄位。 |
| `CdlD3D12Images`、`CdlVkImage`、`CdlVkImages` | 56/8、48/8、336/8 | color、depth、motion、output、曝光、bias current color mask 和保留的 transparency mask。D3D12 傳 `ID3D12Resource*`。Vulkan 經 `NVSDK_NGX_Create_ImageView_Resource_VK` 填 image、view、format、寬高、aspect、mip/layer range，僅輸出設 read/write。 |
| `CdlD3D12Denoise`、`CdlVkDenoise` | 232/8、752/8 | 在對應後端的基本影像後追加 diffuse/specular albedo、法線、粗糙度、兩組 hit distance 與兩個 4×4 矩陣。VK 包裝常駐於參數表，重用前清空未指定資源。 |

[轉換](src/main/cpp/ngx_conversions.hpp) 採用 SDK 的完整 create/eval 型別和 native 布局，兩後端共用逐幀數值。`DlssFlags` 覆蓋 HDR、低解析度與帶 jitter 的 motion、反轉深度、auto exposure、alpha upscaling。
`DlssQuality` 對應 MaxPerf、Balanced、MaxQuality、UltraPerformance、UltraQuality 和 DLAA。
`DlssPreset` 提供 Default、J、K、L、M，按選中的品質指定 `DLSS.Hint.Render.Preset.*`。
上述 SR 的 A–D 已移除，E/F 已棄用，G/H/I/N/O 為保留或回退預設，故不作為可選的 managed 模式。
RR 依 `RayReconstruction.Hint.Render.Preset.*` 選擇預設、D、E 或 F。未提供 RR 分離 alpha 與研究性 G-buffer 欄位，其他可選 guide 保持零值。
`DoSharpening` 已棄用，sharpness 無作用。`pInTransparencyMask` 和 translucency base 為上游保留欄，managed 路徑填零。
[DlssCodes](src/main/kotlin/net/echonolix/caelum/dlss/DlssCodes.kt) 對照所有固定版 `NVSDK_NGX_Result`、feature support flags 和 bridge errors。未知結果由 `DlssResult` 原值傳回。

## 驗證與排除

- [CPU 測試](src/test/kotlin/net/echonolix/caelum/dlss/DlssRuntimeTest.kt) 用受控 FFM upcalls 驗證雙後端資料、錯版本與缺符號、錯誤和回收順序、跨裝置與執行緒拒絕、重開及 COM owner。測試不送假指標給驅動。
- [ABI probe](src/test/cpp/abi_probe.cpp) 驗證 helper 簽名、ProjectID 和 Application ID、旗標、所有正式影像欄、選用遮罩及曝光、動態 subrect、每個品質 preset key，並確認 research 欄清零。[Kotlin 對照](src/test/kotlin/net/echonolix/caelum/dlss/DlssUpstreamTest.kt) 驗證所有生成欄位、存取器與 DLL 匯出。
- [實機查詢 probe](src/test/cpp/requirements_probe.cpp) 對照同一個 DXGI adapter 或 VkPhysicalDevice 的官方與橋接需求查詢，以及兩組 Vulkan 擴充。
  真正渲染以各 [demo](../demos/upscaling/) 模式當次輸出的證據為準。API 可傳 preset、DLAA、動態尺寸、遮罩或 stats 不代表這些選項逐一取得實機正例。
- SR helper 註記研究用途的 GBuffer、tone mapper、3D/reflection motion、particle/animated texture mask、high-res depth、view-space position 及 ray-tracing hit distance 保持零值。RR 的兩個正式 hit distance 入口獨立傳遞。
  SDK 既有 logging、allocation、progress callback 的自訂註冊和除錯工具不在此 SR helper API，保留 NGX 的預設行為與錯誤診斷。
  舊版 `GetParameters`、`Shutdown`、`VULKAN_RequiredExtensions`、無 device 的舊 Vulkan create helper、D3D11、CUDA 和 DLISP 未公開。另見獨立的 [Streamline 綁定](streamline/README.md) 與其支援邊界。
