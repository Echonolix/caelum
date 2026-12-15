# caelum-fsr

Windows x64 上的 AMD FSR 綁定。Super Resolution、Frame Generation 和選配的 Anti-Lag 2 支援 D3D12 與 Vulkan。Ray Regeneration 僅支援 D3D12。固定輸入為 [AMD FSR SDK 2.4.0](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/releases/tag/v2.4.0)。SDK 版本、編譯時的 upscaler API 版本 `4.1.2` 和實際 provider 版本分開記錄。請以 `context.providerVersion` 判斷執行中的演算法。

## 安裝

使用 Caelum BOM 管理版本，加入 `implementation("net.echonolix:caelum-fsr")`。JDK 24 啟動參數加 `--enable-native-access=ALL-UNNAMED`。在應用程式中指定 SDK `Kits/FidelityFX/signedbin` 下的 loader。兩個後端各需同版、同目錄的一對檔案。

| 後端 | loader | upscaler |
| --- | --- | --- |
| D3D12 | `amd_fidelityfx_loader_dx12.dll` | `amd_fidelityfx_upscaler_dx12.dll` |
| Vulkan | `amd_fidelityfx_loader_vk.dll` | `amd_fidelityfx_upscaler_vk.dll` |

`FsrRuntime.load` 依檔名決定後端，核對兩份 AMD 簽署檔的固定 SHA-256，先將指定效果 DLL 載入，再用 Windows 模組路徑查核相同名稱的已載入檔案。每個 runtime 各自解析五個入口。JAR 不含廠商 DLL 或匯入庫，日常編譯與 CPU 測試不用安裝 FSR。來源、簽章與授權見 [UPSTREAM](UPSTREAM.md) 和 [AMD 標頭授權](LICENSE-AMD.txt)。

同一個 loader 可以分別開啟 SR、FG 和 denoiser。AMD loader 在存活期間會快取 effect 的呼叫位址。
`FsrRuntime` 因而按 loader 的實際路徑共用 DLL 生命週期，保留曾啟用的 effect 到最後一個 owner 卸載該 loader。
個別 owner 關閉後不能再使用其函式表。只開啟 SR 時無需提供其他 effect。此規則涵蓋調整解析度時 SR 仍存活、FG 關閉後再開啟的情形。

## 建立與查詢

下例只建立 context 並查詢 provider 和尺寸，沒有提交 GPU 命令。`device` 由呼叫者持有。

```kotlin
import java.nio.file.Path
import net.echonolix.caelum.dxgi.com.ComRef
import net.echonolix.caelum.fsr.*

fun inspectFsr(loader: Path, device: ComRef<*>, display: FsrExtent): FsrVersion =
    FsrRuntime.load(loader).use { runtime ->
        val backend = runtime.d3d12(device)
        val render = backend.renderSize(display, FsrQuality.QUALITY)
        backend.create(render, display).use { context ->
            val required = context.resourceRequirements()
            val phases = context.jitterPhaseCount(render.width, display.width)
            println(context.jitterOffset(0, phases))
            println(required)
            context.providerVersion
        }
    }
```

- Vulkan 對應入口是 `runtime.vulkan(device, getDeviceProcAddr)`。傳入具有原始 parent 的 `VkDevice` 和 `vkGetDeviceProcAddr` 本身的有效 `MemorySegment`。實體裝置從 `device.physicalDevice` 取得。SDK 的 SR 標頭未提供預先列舉 extension 的查詢。FSR 4 文件指定 Vulkan SPIR-V 1.5，仍須由應用程式啟用裝置、provider 和圖形管線所需能力。
- `backend.versions()` 以兩次查詢取得 ID 和名稱，名稱當場複製。未指定 `versionId` 時由 AMD 選擇。若要明選版本，將同一個 `versionId` 傳入每個 backend 查詢及 `create`。查不到的 ID 會在建立前遭拒。建立後再查實際 provider，明選 ID 必須相符。
- `flags` 預設為 `1u`，代表線性 HDR 色彩。建立時可用 `FfxApiCreateContextUpscaleFlags` 的 `value.toUInt()` 組合反向深度、自動曝光、動態解析度等旗標。選用 `onMessage` 或 `allocator` 時，實作必須允許 AMD 在別的執行緒呼叫，且不可重新進入同一 runtime。

## 逐幀錄製

1. 先查 `resourceRequirements()`。D3D12 用 `context.image(resource)` 從 `ID3D12Resource.GetDesc` 取得描述，Vulkan 用 `context.image(image, createInfo)` 立即複製建立資訊。單層、單 mip 且無建立旗標的 2D 圖可用 `image(image, format, extent, usage)`。保留這些綁定供後續幀重用。
2. 輸入通常使用 `state = 4u`，對應 D3D12 非像素著色器讀取和 Vulkan `SHADER_READ_ONLY_OPTIMAL`。輸出需要 UAV 或 storage image，通常使用 `state = 2u` 和 Vulkan `GENERAL`。應用程式負責記錄真正的 barrier。`withState` 只複製綁定並更新宣告狀態。
3. 以 `context.jitterOffset(index, phaseCount)` 的像素偏移渲染輸入影像。將相同偏移放入 `FsrFrame`。預設 motion scale 為 `(1, 1)`，對應以輸入像素為單位的 motion vectors。時間為毫秒，垂直 FOV 為弧度，`preExposure` 必須為正，鏡頭跳切時傳 `reset = true`。
4. 有透明物件時可先用 `generateReactiveMask(commandList, FsrReactiveMask(...))` 產生遮罩。輸出必須先轉成可讀狀態才能作為下一次 dispatch 的輸入。以 `dispatch(commandList, frame)` 錄入 D3D12 圖形命令串列或 Vulkan command buffer。輸出仍由應用程式負責轉換、提交及呈現。
5. 保留裝置、命令串列、資源和函式地址至 GPU 最後一次使用結束。暫停送出新幀並等待 fence，然後依次關閉 context 和 runtime，最後釋放自己的裝置與資源。改變最大尺寸需重建 context。不可跨執行緒、裝置或 context 交換綁定。所有 COM 資源皆為借用，呼叫者不得並行釋放。

### 反應遮罩

[雙後端 demo](../demos/upscaling/README.md) 有兩個明確的遮罩來源。指定 `-PdemoReactive=sdk` 時，以透明合成前後的兩份 HDR 色彩呼叫 `generateReactiveMask`。
Vulkan 上的 3.1.6 會在連續兩次 dispatch 時回收臨時 image view，下一幀錄製前須確定上一幀的 fence 已完成。此等待只用於 Vulkan SDK 遮罩路徑。
2.3.4 的這個 dispatch 在本機回傳成功，但 D3D12 及 Vulkan 都讀回全零，不能當成有效遮罩。一般 SR 和接收外部遮罩兩者可用。
`-PdemoReactive=material` 讓同一個 scene pass 把透明材質覆蓋率寫入 R8_UNORM 第三個色彩附件，再傳給 provider。驗證器會檢查數值與覆蓋面積。

## 已觀察到的 Vulkan 格式警告

在 RTX 5090 D 上使用 FSR 3.1.6 時需要啟用 `VK_KHR_compute_shader_derivatives` 和 `computeDerivativeGroupLinear`。即使應用端的輸出與遮罩格式符合要求，驗證層仍可能對 provider 內部的 storage image 報告格式不符。

- `rw_current_luma` 和 `rw_farthest_depth*` 使用 `R32f` 存取 `VK_FORMAT_R16_SFLOAT`。另有 `rw_dilated_motion_vectors` 和 `rw_spd_mip0` 至 `rw_spd_mip5` 使用 `Rg32f` 存取 `VK_FORMAT_R16G16_SFLOAT`。
- 依 [Khronos 格式相容表](https://docs.vulkan.org/spec/latest/appendices/spirvenv.html#spirvenv-image-formats) 與 [取樣規則](https://docs.vulkan.org/spec/latest/chapters/textures.html#textures-format-validation)，上述明確格式不相容。相關取值可能為未定義的 `poison`，即使這次影像檢查通過，仍有跨裝置或驅動的正確性風險。啟用不帶格式的 storage image 讀寫功能不會改變現有 SPIR-V 的明確格式。
- 這些中間影像由 provider 建立。[2.4.0 SR 建立和設定介面](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/v2.4.0/Kits/FidelityFX/upscalers/include/ffx_upscale.h) 沒有控制它們的格式，且 [VK 後端資源配置回呼](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/v2.4.0/Kits/FidelityFX/api/include/vk/ffx_api_vk.h#L63-L84) 標為尚未實作。本版未找到應用程式可用的正式修正選項。保留驗證訊息，更新 SDK 或 provider 後應重新驗證。

## 錯誤和原始介面

`FsrException` 保留 `operation`、`api`、無號 `code` 和已知的 `provider`。`4` 表示找不到 provider，`7` 表示 provider 不支援新描述符。缺檔、SHA 不符、缺符號和無效 ownership 會各自報錯。失敗不會自動切換廠商。callback 例外會留在 JVM 內，在受控邊界保留原始原因。

原始函式表為 `runtime.raw`。用 `allocateContextCell(arena)` 建立清零的 `ffxContext*`，以 `structs` 套件的 `allocate(scope) { … }` 配置描述符和預設 tag。具型別入口會拒絕跨表使用，成功銷毀前保留與建立時相同的配置回呼指標。若直接使用 `MemorySegment` 多載，完整的 tag、pNext、指標層級、借用期間、錯誤碼和釋放責任均由呼叫者管理。所有建立用的原生指標和 callback stub 必須活到 `ffxDestroyContext` 返回。詳細範圍見 [SURFACE](SURFACE.md)。

## 選配幀生成

`FsrFrameGeneration.load(loaderDll)` 只載入同後端 loader 與已簽署的 `amd_fidelityfx_framegeneration_dx12.dll` 或 `amd_fidelityfx_framegeneration_vk.dll`。不需要 SR、Anti-Lag 或原生適配層。應用程式需保證同一個執行緒依序處理 configure、prepare、Present 和銷毀。非同步回呼的參數只在本次回呼期間有效。

1. 用 `lib.d3d12(device)` 或 `lib.vulkan(device, getDeviceProcAddr)` 取得 backend。分別呼叫 `versions()` 和 `swapchainVersions()`。為兩個 context 各選其自己的 `versionId`，或省略以使用 SDK 自選。建立時各自鏈接 API 版本結構，FG 為 4.0.2，兩種 swapchain 皆為 4.0.0。
2. D3D12 使用 `backend.createSwapchainForHwnd(factory, gameQueue, hwnd, desc)`。傳入原生 `DXGI_SWAP_CHAIN_DESC1`，全螢幕描述可省略。`proxy.swapchain` 是借用給應用的 `IDXGISwapChain4`，建立時交回的一份 COM 參考由 proxy 接管。使用一般的 `GetBuffer`、`Present` 和 `ResizeBuffers`。釋放應用端額外查詢得到的介面，不自行關閉這份參考。
3. Vulkan 使用 `backend.createSwapchain(info.ptr(), game, compute, present, acquire)`。每項 `FsrVkQueue` 帶 queue 與 family index。遊戲使用圖形 queue，非同步計算使用 compute queue，呈現使用支援 transfer、present 及所選合成功能的 queue，acquire 另用一個 queue。若同一個 queue 承擔多項工作，所有別名均須提供會同步提交的 `PFN_vkQueueSubmitFFXAPI`。傳入 `replace` 時，舊 handle 由 SDK 接管，`info.oldSwapchain` 如非空須指向同一個 handle，應用端不得再銷毀。新鏈使用 `proxy.images()`、`proxy.acquire(...)`、`proxy.present(game.queue, info.ptr())`、`proxy.lastPresentCount()` 和 `proxy.recreate(...)`。請勿把新鏈交給原本的 KHR swapchain 函式。需要 HDR 時先啟用對應擴充，再用 `setHdrMetadata`。
4. 呼叫 `proxy.createFrameGeneration(maxRenderSize, displaySize, backBufferFormat)`。格式用 `FsrResources.surfaceFormatDX12` 或 `surfaceFormatVK`。用新 context 的 `image(...)` 建立 depth、motion vector 和 UI 借用。反向深度旗標為 `8u`，HDR 為 `32u`。每次提交前 `generator.prepare(commandList, frame)` 先同步 UI，接著 configure，再以相同的 `frameId` 呼叫 PrepareV2。一般情況每幀加一，切鏡指定 reset。使用攝影機的世界空間位置和歸一化方向，FOV 為弧度。停用幀仍更新配置。Present 透過 SDK 回呼自動 dispatch。
5. 自動 UI 合成模式將不含 UI 的畫面寫入 backbuffer，另傳帶 alpha 的 `ui`。`uiFlags = 2u` 使用 SDK 雙緩衝，`3u` 另啟用預乘 alpha。已有 UI 的 backbuffer 若要另作 UI 分離，建立時需指定 `hudlessFormat`，逐幀提供同格式的 `hudlessColor`。可選的 `FsrPresentCallback` 接管整個合成工作，需自行錄製輸出。回呼錯誤透過 `checkCallbacks()` 報告。`dispatchCount` 和 `generatedFrames` 分別是成功 dispatch 的次數和當時的輸出數，請另以呈現計數與擷取驗證實際送顯。
6. 停止提交，等待應用端 fence 完成。Vulkan 先呼叫 `proxy.waitForPresents()` 等待呈現執行緒，再呼叫 [`vkDeviceWaitIdle`](https://docs.vulkan.org/refpages/latest/refpages/source/vkDeviceWaitIdle.html) 同步所有佇列。`generator.close()` 停用 FG、等待呈現、取消 UI 並釋放 FG context。釋放舊 image view 和額外 backbuffer 參考後才能 resize，接著建立新的 generator。最後 `proxy.close()` 先銷毀 swapchain context，才釋放 COM 參考或經替換函式銷毀 VkSwapchainKHR，之後才關閉 loader 和裝置。

**已知限制**　[通用版本指南](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/v2.4.0/Kits/FidelityFX/docs/getting-started/ffx-api.md#L393) 說明可查詢已建立的 context。簽署版 Vulkan swapchain 3.1.7 的 `proxy.providerVersion` 可能在 `ffxQuery(0x6)` 回傳 `6`（`FFX_API_RETURN_ERROR_PARAMETER`）。此處保留原始錯誤。選版時應分開記錄 `swapchainVersions()`、明確請求的版本及實際查詢結果。

Vulkan 替換交換鏈即使停用 FG，在關閉時仍可能留下 `AMD FSR FrameRenderedSemaphore` 等物件。啟用後另見 `rw_output` 的三分量寫入對應四分量影像，觸發 `VUID-vkCmdDispatch-OpImageWrite-08795`。兩種 `composeOnPresentQueue` 設定都可能出現這些錯誤。

## 選配 Ray Regeneration

[官方需求](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/v2.4.0/Kits/FidelityFX/docs/techniques/denoising.md#L1184-L1188) 為 Windows 11、D3D12 Shader Model 6.6 和 Radeon RX 9000 系列或更新的 GPU。`FsrDenoiser.load(loaderDll)` 只開啟 `amd_fidelityfx_loader_dx12.dll` 及 `amd_fidelityfx_denoiser_dx12.dll`，不依賴 SR、FG 或 Vulkan 原生執行庫。先核對裝置，再以 `lib.d3d12(device).versions()` 查詢可用 provider。零個版本或 `FFX_API_RETURN_NO_PROVIDER` 表示不可使用。

物件層選用 Indirect Specular，以渲染解析度處理未交錯採樣的間接鏡面反射。`backend.gpuMemoryUsage` 可先估算記憶體。`backend.createIndirectSpecular(maxRenderSize, flags, versionId)` 建立獨立 context，API 版本 1.2.1 存於建立結構。`flags = 2u` 開啟 SDK 驗證。用 `context.image(...)` 分別借用下列資源，讀取通常為 `state = 4u`，分離的輸出需有 UAV usage 並在寫入時使用 `state = 2u`。

| 輸入 | 編碼 |
| --- | --- |
| `input`、`output` | 例如 RGBA16F。RGB 為未乘第一跳 albedo 的間接鏡面輻射，A 為光線命中距離。輸出保留 A。 |
| `linearDepth` | 有正負號的 view-space Z，例如 R32F。 |
| `motionVectors` | RG 為上一幀 UV 減當前 UV，B 為上一幀減當前幀的線性深度。此約定用預設 `motionVectorScale = (1,1,1)`。 |
| `normals` | RG 為映到 [0,1] 的八面體法線，B 為線性粗糙度，A 為材質編號除以 3，預設材質填 0。 |
| `specularAlbedo`、`diffuseAlbedo` | RGB 為第一跳 albedo。管理層預設 `nonEncodedAlbedo = true` 對應線性輸入。若軟體已取平方根則傳 false。 |

在 `FsrDenoiserFrame` 傳入連續的 `UInt` 幀號、兩個各 16 個浮點數的矩陣、絕對深度界限、像素單位的 jitter 和世界空間相機位移（上一幀減當前幀）。view 將世界座標轉到攝影機空間。projection 不含 jitter。列向量右乘矩陣，記憶體以 row-major 連續排列。切鏡用 `reset = true`。`context.dispatch(commandList, frame)` 只錄製命令，應用端負責 barrier、提交和 fence。先比對獨立的降噪輸出，再乘回第一跳 specular albedo 並合成其他光照，轉成讀取狀態後用 SR context 自己的 `image(...)` 重新借用。GPU 完成後先關閉 context，最後關閉 lib 及裝置。

## 選配低延遲

D3D12 依 [AMD Anti-Lag 2 指南](https://gpuopen.com/learn/integrating-amd-radeon-anti-lag-2-sdk-in-your-game/) 另建適配層。更新驅動並取得 [固定輸入](UPSTREAM.md) 後執行以下命令。

```powershell
$env:CAELUM_ANTILAG_SDK = 'D:\SDK\AntiLag2-SDK-2.0.0a'
$env:CAELUM_VULKAN_HEADERS = 'D:\SDK\Vulkan-Headers-1.4.365\include'
.\gradlew.bat :caelum-fsr:buildAntiLagBridge :caelum-fsr:verifyAntiLagAbi
```

`FsrAntiLagD3D12.open(Path.of("fsr/build/antilag/caelum_antilag2.dll"), device)` 只在 `S_OK` 時建立實例。缺 AMD D3D12 驅動時 SDK 常回 `E_HANDLE`，`FsrAntiLagException.hresult` 原樣保留。每幀輪詢輸入前呼叫 `update(frameId, enabled, maxFps)`，停用也要傳遞，`0u` 表示不限 FPS。只在搭配 FSR FG 時，提交主渲染後、Present 前呼叫 `markEndOfFrameRendering(frameId, swapchain)`。先等待呈現工作完成，呼叫 `detachSwapchain()` 再換鏈。釋放裝置前 `close()`。

Vulkan 直接用 [VK_AMD_anti_lag](https://docs.vulkan.org/refpages/latest/refpages/source/VK_AMD_anti_lag.html)，不載入上述 DLL。先以 `FsrAntiLagVulkan.supports(physicalDevice, availableExtensions)` 查詢，成功後建立裝置時啟用該 extension 及 `VkPhysicalDeviceAntiLagFeaturesAMD.antiLag`。以實際啟用狀態呼叫 `FsrAntiLagVulkan.open(device, extensionEnabled, featureEnabled)`。在輪詢輸入前 `input(frameId, enabled, maxFps)`，緊接 `vkQueuePresentKHR` 前 `present(frameId)`。兩次使用相同的非負 64 位編號，每個新輸入編號嚴格遞增。`close()` 停用節流，遺漏呈現時報錯。兩個後端皆由建立者執行緒操作，裝置生命週期由呼叫者負責。勿同時啟用另一個節流機制。

## 驗證

```powershell
.\gradlew.bat :caelum-fsr:ktgen :caelum-fsr:compileKotlin :caelum-fsr:test
$env:CAELUM_FSR_SDK = 'D:\SDK\FidelityFX-SDK-2.4.0'
$env:CAELUM_VULKAN_HEADERS = 'D:\SDK\Vulkan-Headers-1.4.365\include'
.\gradlew.bat :caelum-fsr:verifyUpstreamAbi
.\gradlew.bat :caelum-fsr:verifyFrameGenerationAbi
.\gradlew.bat :caelum-fsr:verifyDenoiserAbi
```

原生 ABI 任務需要 Windows x64、Clang、LLVM `llvm-readobj`、MSVC / Windows SDK、`py -3` 和對應固定 SDK。`verifyDenoiserAbi` 只需 D3D12 相關輸入。各任務比對原始標頭、Kotlin 生成品、實際 DLL 的匯出與受控原生呼叫。真實 GPU 錄製與畫面驗證由 [upscaling demo](../demos/upscaling/) 執行，結果須依裝置、後端、provider 和選項分開判讀。
