# 選用 Streamline 橋接

`caelum-dlss` 在 Windows x86-64 提供兩個獨立的 native 入口。[NGX](../README.md) 負責獨立 SR 與 Ray Reconstruction。
此處的 `net.echonolix.caelum.dlss.streamline` 在建立圖形物件前選定 NVIDIA interposer，支援 D3D12、Vulkan 的 Reflex、PCL、DLSS-G 及由 Streamline 管理的 DLSS SR。
同一組 graphics objects 全程沿用選定的分派與 NGX 所有者。

## 固定版本與建置

使用 NVIDIA [Streamline v2.14.16](https://github.com/NVIDIA-RTX/Streamline/releases/tag/v2.14.16) 的 Windows x64 正式套件 `streamline-sdk-v2.14.16.zip`，原始碼 [625db07d4bca5abc67d781c42af7e7fb0761f1b6](https://github.com/NVIDIA-RTX/Streamline/tree/625db07d4bca5abc67d781c42af7e7fb0761f1b6)。
壓縮檔 276,016,170 bytes，發布頁 SHA-256 為 `32041e51db0cab709a271b72a352281b690c2abbd669a827809401a5dd23956b`。
保留 `include` 與 `bin/x64`，不要將 `development` 庫混入正式目錄。24 個正式標頭已與 tag 逐位核對。
[固定清單](upstream.sha256) 另列三份授權文件與九個 production DLL。取得、部署與分發條款見 [NOTICE](../NOTICE.md)。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-24'
$env:CAELUM_STREAMLINE_SDK = 'D:\SDKs\streamline-sdk-v2.14.16'
$env:CAELUM_LLVM_BIN = 'C:\Program Files\LLVM\bin'
.\gradlew.bat :caelum-dlss:buildStreamlineBridge :caelum-dlss:verifyStreamlineAbi
.\gradlew.bat :caelum-dlss:verifyStreamlineStartup
```

- `buildStreamlineBridge` 只讀正式標頭，輸出 `dlss/build/native/windows-x86_64/caelum_dlss_sl.dll`。工具鏈與 C++ 旗標見 [UPSTREAM](../UPSTREAM.md)。無 NGX 或 SL import library 依賴。
- `verifyStreamlineAbi` 另讀正式 `sl.interposer.dll` 匯出，編譯 [獨立探針](test/sl_abi_probe.cpp)，核對橋接、SDK 型別、列舉與 [JVM getter/setter](../src/test/kotlin/net/echonolix/caelum/dlss/streamline/StreamlineUpstreamTest.kt)。這一項不初始化圖形裝置。
- `verifyStreamlineStartup` 另需正式執行庫及相容驅動，兩個後端各用獨立 JVM。驗證簽章、`slInit`、四個功能版本與 requirements、分派及 `slShutdown`。D3D12 額外從系統建立 DXGI factory，檢查手動升級、再次升級與解包後的 COM 身分和引用平衡。保留 `build/native/windows-x86_64/sl-startup-*/sl.log`。
- 日常 `ktgen`、`test` 和獨立 NGX 任務無需設定 Streamline 的環境變數。橋接、NVIDIA 標頭、匯入庫、外掛與模型都只在本機使用。

## 初始化與所有權

應用 JVM 加 `--enable-native-access=ALL-UNNAMED`。在建立任何圖形物件之前執行 [StreamlineRuntime.load](../src/main/kotlin/net/echonolix/caelum/dlss/streamline/StreamlineRuntime.kt)。
使用橋接檔、SDK 根目錄及可寫資料目錄的絕對路徑，專案 UUID 與引擎版本沿用應用固定值。

```kotlin
import net.echonolix.caelum.dlss.streamline.*

val sl = StreamlineRuntime.load(
    bridge, sdk, dataDirectory, backend, projectId, engineVersion,
    frameGeneration = true, superResolution = true,
)
```

`frameGeneration` 及 `superResolution` 預設為 false。Reflex 與 PCL 可以單獨使用，開啟其中任一選項時仍由同一個 SL session 管理所有外掛。
Kotlin 在載入前驗證 `sl.interposer.dll`、`sl.common.dll`、`sl.reflex.dll`、`sl.pcl.dll` 和 `NvLowLatencyVk.dll` 的雜湊。
SR 加驗 `sl.dlss.dll` 與 `nvngx_dlss.dll`，FG 加驗 `sl.dlss_g.dll` 與 `nvngx_dlssg.dll`。
[C++ 入口](src/caelum_dlss_sl.cpp) 執行正式 `sl::security::verifyEmbeddedSignature`，按絕對路徑載入 interposer 並核對已載入路徑。停用 OTA 與下載版外掛，啟用逐幀標記。外掛函式在裝置建立後經 `slGetFeatureFunction` 取得，每個 session 獨立持有。
應使用可信且不會在檢查與執行之間被改寫的 SDK 目錄。

| 階段 | D3D12 | Vulkan |
| --- | --- | --- |
| 建立前 | 用 `d3d12ProcAddress` 的 `CreateDXGIFactory2` 或其舊版建立 factory。用 adapter 的 LUID 探測功能。 | 由 `vkGetInstanceProcAddr`、`vkGetDeviceProcAddr` 取得全域、instance、device 及 swapchain 的整條分派，包含 `vkCreateInstance` 和 `vkCreateDevice`。 |
| 選裝置 | `sl.support(feature, adapter)` 接受 `IDXGIAdapter*` 系列的 `ComRef`。用代理的 `D3D12CreateDevice` 建立，再執行 `sl.setD3DDevice(device)`。 | `sl.support(feature, physicalDevice)` 接受選定的 `VkPhysicalDevice`。裝置建立後 `sl.setVulkanDevice(device)` 只記錄 owner，代理已傳入 Vulkan 資訊。 |
| 呈現 | 使用同一代理 factory 和對應的 queue 建立 swapchain。每個實際渲染幀查當前 back buffer index。 | 同一條代理分派處理 swapchain 的建立、取得影像、present、等待與銷毀。嚴禁另取普通 loader 的 GDPA。 |

[初始化指南](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/docs/ProgrammingGuide.md) 與 [Vulkan helper](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/include/sl_helpers_vk.h) 說明自動代理與手動掛接的區別。
此橋接走自動代理，Vulkan 不再呼叫 `slSetVulkanInfo`。`requirements(feature)` 保留擴充、Vulkan 1.2/1.3 features、額外 queue、OS/driver 限制及所需資源。代理會補充要求，應用不要自行同時啟用互斥的 KHR 與 EXT buffer device address。
已由 D3D 代理建立的物件不再升級。第三方庫繞過代理時，可以在首次使用前用 `upgradeD3D12Interface` 取得 device、factory 或 swapchain 的新 owner。
`nativeD3D12Interface` 解包供其他 SDK 使用。兩者都保留原 `ComPtr`，傳回的新 `ComPtr` 各需釋放一次。

## Reflex 和 PCL

以 `sl.support(...).supported`、`sl.isLoaded(...)`、`sl.featureVersion(...)` 分開確認能力、載入狀態和版本。要顯示低延遲模式，另查 `sl.reflexState().lowLatencyAvailable`。
`sl.pclState().statsWindowMessage` 可供事件迴圈處理 PCL ping。開啟 `includeReports = true` 讀出 64 筆含 GPU、CPU 和第二版欄位的原始記錄，只有 `latencyReportAvailable` 成立時才解讀。

```kotlin
check(sl.setPcl() == 0)
check(sl.setReflex(SlReflexMode.LOW_LATENCY) == 0)
val frame = sl.beginFrame(frameId)
check(frame.sleep() == 0)
check(frame.marker(SlMarker.SIMULATION_START) == 0)
sampleInputAndSimulate()
check(frame.marker(SlMarker.SIMULATION_END) == 0)
check(frame.marker(SlMarker.RENDER_SUBMIT_START) == 0)
recordAndSubmit(frame)
check(frame.marker(SlMarker.RENDER_SUBMIT_END) == 0)
check(frame.marker(SlMarker.PRESENT_START) == 0)
present()
check(frame.marker(SlMarker.PRESENT_END) == 0)
frame.finish()
```

上例假定兩個功能皆可用。每個應用幀只取一次原生 `sl::FrameToken`，ID 單調遞增，marker、camera、constants、tag、evaluate 與 present 配對。
PCL 標記支援獨立使用。依 [Reflex 指南](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/docs/ProgrammingGuideReflex.md)，只要兩項都支援，模式為 `OFF` 時仍繼續 sleep 和標記。避免另加一個節流器。
`frame.setCamera` 與 `frame.predictedCamera` 傳遞獨立的 Reflex camera 資料。時間戳及函式成功本身不足以證明端到端延遲下降。

## SR 與 DLSS-G

1. 用 `SlDlssOptions(quality, outputWidth, outputHeight, hdr, autoExposure)` 查 `sl.optimalSettings(options)`，按實際尺寸建圖，再呼叫 `sl.setDlss(options)`。`quality = null` 關閉 SR。
2. 插幀前先確認 `SlFeature.DLSS_G`，依 `requirements` 檢查硬體排程、垂直同步與輸出規格。啟用 Reflex，查 `sl.dlssGState()` 的 `minWidthOrHeight`、`numFramesToGenerateMax` 和 `isDynamicMfgSupported`。
3. 由 `sl.setDlssG(SlDlssGOptions(SlDlssGMode.ON, numFramesToGenerate = 1))` 啟用 2×。固定模式的參數只計算插入幀，必須在查得的範圍內。`DYNAMIC` 僅允許查詢支援的 D3D12，`dynamicTargetFrameRate = 0f` 使用顯示器刷新率。`BLOCK_NO_QUEUES` 僅限 Vulkan，使用者必須自己等輸入完成 fence。
4. 每個 viewport 每幀共用一次 `frame.constants(SlConstants(...))`。使用不含 jitter 的 row-major 4×4 矩陣，給出 camera view 到 clip 及其逆、目前 clip 到前幀 clip 及其逆。FOV 用弧度、jitter 用輸入像素，像素位移的 MV scale 通常是寬高倒數。提供真實相機位置、正交方向、深度規則以及切鏡 reset。
5. `frame.tag(command, tags)` 可分批送入。`SlD3D12Tag` 攜帶原生資源狀態，`SlVulkanTag` 攜帶同裝置的影像、view、memory、layout、usage 和格式。`SlLifecycle.NOW` 表示只能在本次標記時使用，允許 SL 立即複製。`UNTIL_EVALUATE` 與 `UNTIL_PRESENT` 由應用保證在對應時點仍有效，狀態應匹配實際使用時點。
6. SR 標記 `SCALING_INPUT_COLOR`、`SCALING_OUTPUT_COLOR`、`DEPTH`、`MOTION_VECTORS` 及可選曝光／偏置，錄製 `frame.evaluateDlss(command)`。DLSS-G 消費深度、motion、`HUD_LESS_COLOR` 和有 alpha 的 `UI_COLOR_AND_ALPHA`，由代理 present 觸發。共用深度及 motion 時保留至 present。
7. 在呈現執行緒按量測間隔查 `sl.dlssGState()`。`numFramesActuallyPresented` 為上次查詢後的增量。`status` 對照 `SlDlssGStatus`，`lastApiError` 保留該區間原生回呼回報的最後一個 HRESULT 或 VkResult。跨 queue 修改或釋放時，須先等 `inputsProcessingCompletionFence` 與 `lastPresentInputsProcessingCompletionFenceValue`。SDK 計數、實際顯示追蹤與插幀畫面需分別驗證。
8. 選單、暫停或換尺寸前用當幀的 `frame.clearTags()` 解除保留參考，關閉插幀、等候 GPU 及呈現完成，按需求 `freeResources` 和重建 swapchain。重建後重查尺寸並重設歷史。

細節見 NVIDIA [DLSS](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/docs/ProgrammingGuideDLSS.md) 和 [DLSS-G](https://github.com/NVIDIA-RTX/Streamline/blob/v2.14.16/docs/ProgrammingGuideDLSS_G.md)。
生產環境需根據實際能力選擇倍數、輸出尺寸、同步與 UI 重組策略。

## 雙後端驗證

[demo](../../demos/upscaling/README.md) 在 Vulkan 啟用 `VK_NV_low_latency2` 時一併要求 `VK_KHR_present_id`。
Vulkan 沒有對應的 controller input 標記，`INPUT_SAMPLE` 只記 CPU 時間，其他六個配對事件仍送至 PCL。D3D12 另送 controller input。
使用 Streamline 時由 demo 的 Gradle 任務設定 `VK_LAYER_VALIDATE_SYNC=1`。兩邊的 Reflex 開關測例均通過，這些記錄不能量出端到端延遲。

Vulkan DLSS-G 有已知的同步驗證錯誤。Khronos 驗證層 1.4.313 與 1.4.370 在 RTX 5090 D 上均對 `nv.ngx.dlssg.resource`、代理 swapchain 貼圖和呈現訊號量報告同步問題。
請分開檢查 [視窗擷取](../../demos/upscaling/README.md#驗證可見插幀) 和圖形驗證結果。若要隔離問題，可關閉插幀，單獨啟用 NGX SR 或 Reflex。

## 釋放與回傳

使用建立 session 的同一個執行緒。停止新幀後，先關閉 DLSS-G，再關閉 SR 和 Reflex。確認 GPU、swapchain 及插幀輸入完成，釋放 feature 資源。
圖形物件尚存時先 `sl.shutdown()`，等代理 swapchain、裝置和 instance 均釋放後，最後 `sl.close()` 卸載橋接與 interposer。
錯誤路徑的 `close` 會補執行尚未呼叫的 shutdown。所有資源由應用持有直到其最後使用點，包含 SDK 回傳的 fence 在內不得自行釋放借用物件。

`StreamlineRaw` 僅透過指定 DLL 的 `SymbolLookup.libraryLookup` 和精確 `invokeExact` 呼叫 [31 個 C 匯出](include/caelum_dlss_sl.h)。
`sl::Result` 的非負值原樣回傳，0 成功。負值是 Caelum 的橋接錯誤。物件層在橋接失敗或無法取得必要查詢資料時拋 `StreamlineException`，保留原始代碼與即時複製的診斷。
`SlCode.fromRaw` 只解讀固定版已知值。每個函式位址、frame token 和 SDK 指標均限所屬 session 的作用期。

Windows x64 探針比對結構布局、橋接匯出、interposer 入口與常數。正式 SDK 啟動測試另核對兩項 NGX 功能版本。工具鏈和固定輸入見 [UPSTREAM](../UPSTREAM.md)。
