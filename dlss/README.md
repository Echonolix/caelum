# caelum-dlss

Windows x86-64 的 NVIDIA DLSS Super Resolution 與 Ray Reconstruction 綁定，支援 D3D12 和 Vulkan。使用應用程式自己的裝置、命令錄製、資源與同步。
Kotlin 物件層位於 `net.echonolix.caelum.dlss`，C 資料結構由 [Caelum bridge ABI](include/caelum_dlss_ngx.h) 生成。
[NGX 對照表](SURFACE.md) 說明各欄位、回傳值及驗證範圍。[Streamline](streamline/README.md) 提供獨立的 Reflex、PCL、DLSS-G 和 SL 管理的 SR 路徑。

## 環境和建置

依根專案使用 JDK 24 和相鄰的 `../ktgen`，應用 JVM 加上 `--enable-native-access=ALL-UNNAMED`。
`:caelum-dlss:ktgen`、`:caelum-dlss:compileKotlin` 和 `:caelum-dlss:test` 只需要 Caelum 的 [C 生成工具](../codegen-c/README.md) 及專案依賴。
正常建置與載入類別不會初始化 NGX。NGX 僅在指定橋接路徑時載入。

使用者另行取得 [DLSS SDK v310.9.16](https://github.com/NVIDIA/DLSS/releases/tag/v310.9.16) 及 [Vulkan-Headers v1.4.365](https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.4.365)，
依 [來源與指紋](UPSTREAM.md) 保留官方目錄結構與真實的二進位檔。需要 Windows SDK 10.0.22621.0、MSVC x64 工具和 LLVM。從倉庫根目錄執行以下 PowerShell 命令，將路徑換成實際位置。

```powershell
$env:CAELUM_DLSS_SDK = 'D:\SDKs\DLSS-310.9.16'
$env:CAELUM_VULKAN_HEADERS = 'D:\SDKs\Vulkan-Headers-1.4.365\include'
$env:CAELUM_LLVM_BIN = 'C:\Program Files\LLVM\bin'
.\gradlew.bat :caelum-dlss:buildNgxBridge :caelum-dlss:verifyUpstreamAbi
```

- `buildNgxBridge` 以 `/MD` 連結固定版 `x64/nvsdk_ngx_d.lib`，輸出 `dlss/build/native/windows-x86_64/caelum_dlss_ngx.dll`。
- `verifyUpstreamAbi` 使用原生編譯器和真實 bridge，比對 JVM 與 C ABI、匯出、欄位及 NGX helper。這項驗證不需要 RTX 或 feature DLL。
- `verifyNgxRequirements` 另需安裝 NVIDIA 驅動、支援 DLSS 的顯示卡、Windows Vulkan loader 及 `lib/Windows_x86_64/rel/nvngx_dlss.dll`。
  它在同一個 DXGI adapter 或 Vulkan 實體裝置上分別呼叫官方 SDK 與橋接，核對需求及擴充清單，輸出 `build/native/windows-x86_64/requirements.txt`。不建立邏輯裝置或渲染。
- `verifyDlssdRequirements` 對光線重建執行相同對照，改用 `lib/Windows_x86_64/rel/nvngx_dlssd.dll`，輸出 `dlssd-requirements.txt`。兩個需求任務分開核對各自的功能 DLL。
- 實際錄製、提交、等待、畫面回讀及兩次重建由 [雙後端 demo](../demos/upscaling/) 測試。建置與 CPU 對照結果不能代表 GPU 執行成功。

JAR 由專案的 BOM 選擇版本，對外依賴 `caelum-core`、`caelum-vulkan` 和 `caelum-dxgi`。
橋接、官方 SDK 和執行庫由使用者在本機提供，見 [授權說明](NOTICE.md)。

## 接入

將 `DlssProject` 的 `projectId` 設為應用固定且唯一的 UUID，`engineVersion` 填自有引擎版本。
`dataDirectory` 必須可寫。SR 的 `featureDll` 是 `nvngx_dlss.dll` 的絕對檔案路徑。橋接將所在目錄傳給 NGX 的 `PathListInfo`。
只有 NVIDIA 已核發 Application ID 時才指定 `applicationId`，未指定時使用 `Init_with_ProjectID`。需求查詢及初始化沿用相同資料。
NGX 仍依其搜尋及驅動更新機制選擇實作，提供的 DLL 版本不能代替實際模型版本。

以下 D3D12 範例假定 `begin` 每次傳回正在錄製的 command list，`submitAndWait` 關閉並提交該 list、等待 fence。
`render` 依 `settings` 建立或重用影像，輸入轉為 `NON_PIXEL_SHADER_RESOURCE`，輸出轉為 `UNORDERED_ACCESS`。
由應用提供完整 GPU 同步及錯誤時的清場動作。

```kotlin
import net.echonolix.caelum.dlss.*
import net.echonolix.caelum.dxgi.com.ComRef
import java.nio.file.Path

fun renderDlssFrame(
    bridge: Path,
    project: DlssProject,
    adapter: ComRef<*>,
    device: ComRef<*>,
    begin: () -> ComRef<*>,
    submitAndWait: () -> Unit,
    render: (ComRef<*>, DlssSettings) -> List<ComRef<*>>,
    drain: () -> Unit,
): UInt = DlssRuntime.load(bridge).use { runtime ->
    val requirements = runtime.d3d12Requirements(project, adapter)
    check(requirements.supported) { requirements.toString() }
    runtime.createD3D12Session(project, device).use { session ->
        check(session.capabilities.available) { session.capabilities.toString() }
        val settings = session.optimalSettings(1920, 1080, DlssQuality.QUALITY)
        session.createFeature(begin(), settings).use { feature ->
            try {
                submitAndWait()
                val list = begin()
                val (color, depth, motion, output) = render(list, settings)
                val result = feature.evaluate(list, color, depth, motion, output, 0f, 0f, reset = true)
                submitAndWait()
                result
            } finally {
                drain()
            }
        }
    }
}
```

持續渲染時，在同一 feature 上逐幀 Evaluate，首次、切鏡或重建後設 `reset = true`。
jitter 為輸入像素，motion 預設已在輸入像素空間，`mvScaleX/Y` 為 1。
預設旗標為 HDR、低解析度 motion、一般深度，可透過 `DlssCreateOptions` 指定其他有效旗標和 preset。
輸入 `renderWidth/Height` 必須落在同一 session 查得的動態範圍，品質或輸出尺寸改變時先等待 GPU，再重建 feature。
提供的曝光紋理與 `biasCurrentColorMask` 均為借用。`DlssFrameOptions` 接受正值曝光係數、各個 subrect 基點和毫秒幀時間。

### 光線重建

用同一個 `DlssProject` 的 `copy(feature = DlssFeatureKind.RAY_RECONSTRUCTION, featureDll = rrPath)` 指定 `nvngx_dlssd.dll`。
先用這份 RR 設定查需求與 Vulkan 擴充，再建立 session。能力、尺寸與統計由 RR 專用入口查詢。每個 session 僅建立選定的 feature。
`session.createRayReconstructionFeature(command, settings, DlssdCreateOptions(...))` 在兩後端沿用相同的命令提交與回收順序。

```kotlin
val result = feature.evaluate(
    command, noisyColor, depth, motion, output, diffuseAlbedo, specularAlbedo, normals, roughness,
    worldToView, viewToClip, jitterX, jitterY, reset,
    diffuseHitDistance = diffuseDistance, specularHitDistance = specularDistance,
    options = DlssFrameOptions(frameTimeMs = deltaMs),
)
```

這段程式在錄製期間執行。兩個矩陣分別為當前幀 world-to-view 與 view-to-clip，各傳 16 個有限浮點值，橋接保留原始排列。
傳入與同一幀 noisy radiance、深度、motion 對齊的 diffuse/specular albedo、法線與粗糙度。材質及 hit distance 紋理從座標零開始，大小至少涵蓋輸入範圍。
預設硬體深度、獨立粗糙度紋理。選 `linearDepth = true` 時傳線性深度，`packedRoughness = true` 時將粗糙度放在 normals.w 並傳 `roughness = null`。
`DlssdPreset` 可選預設、D、E、F。第一次、切鏡或資源重建時設 reset。DLUnified 直接產生最終解析度的重建結果，無需再接 SR。
目前未接獨立 alpha 紋理、DoF 與分階段材質遮罩。DLSSD 輸入以這組有明確資料來源的導引紋理為限。

[雙後端 demo](../demos/upscaling/README.md) 採用 `DlssdPreset.E`、打包粗糙度與硬體深度。
在 RTX 5090 D 搭配固定 DLL 的測試中，使用 `DEFAULT` 或 `F` 時，Vulkan 同步驗證在 `nv.ngx.dlssd.Evaluate` 的內部 layout transition 與 `vkCmdClearColorImage` 之間回報寫入衝突。
指定 E 可避開這組錯誤。綁定預設值仍是 `DEFAULT`，傳入的 preset 是提示，實際採用的模型版本未知。

### Vulkan 的建立順序

1. 建立 instance 前取得 `runtime.vulkanInstanceExtensions(project)`，先確認擴充可用，與應用需求合併後啟用。
2. 對選中的 `VkPhysicalDevice` 呼叫 `vulkanRequirements(project, physicalDevice)` 與 `vulkanDeviceExtensions(project, physicalDevice)`。
   確認支援並啟用回傳的 device extensions。若裝置已存在，可用 `checkVulkanExtensions` 傳入實際啟用的兩組名稱檢查是否需要重建。
3. 用同一個裝置及實際 GIPA、GDPA 原生函式位址呼叫 `createVulkanSession(project, device, getInstanceProcAddr, getDeviceProcAddr)`。
   查詢尺寸、在錄製中的 `VkCommandBuffer` 建立 feature、提交並等 fence，再錄製 Evaluate。
4. 將同一裝置的 `VkImage`、`VkImageView`、`VkFormat`、尺寸與有效 subresource range 放入 `DlssVulkanImage`。
   一般 color aspect 為 1，深度影像使用 2。結束 render pass 後提供可供 shader 讀取的輸入和 `GENERAL` 的可寫輸出，處理前後存取、layout transition 及必要的 queue ownership。
   此版 NGX 在 Evaluate 期間也可能用 `vkCmdClearColorImage` 清理輸出。輸出需允許 transfer destination，前後同步須同時覆蓋 compute shader 存取和 transfer clear 寫入。

## 所有權與錯誤

- managed runtime、session 與 feature 限建立它們的執行緒。父物件仍有子物件時拒絕關閉。每個裝置只能有一個有效 NGX session。使用 [Streamline](streamline/README.md) 時由其管理 NGX；同一 JVM 的 managed API 會拒絕同時啟動兩種模式。
- `ComPtr` 裝置持有一份拷貝，`ComRef` 裝置借用至 shutdown。使用 `ComPtr` 的 frame 呼叫持有其完整生命週期鎖。
  其他 COM 與 Vulkan 物件皆由應用保留，GPU 完成前不得釋放或重用其資源。Vulkan loader 函式位址須保持有效。
- 等待 GPU 後依 feature、session、裝置與其他後端資源、runtime 的次序釋放。每張 NGX table 各銷毀一次。手動使用 `DlssRaw` 時，呼叫端負責追蹤其所有 opaque handle，釋放完才能關閉 runtime。
- 缺檔案、缺匯出、`DlssAbiException`、不支援的 `DlssRequirements.supportFlags` 及 `DlssException` 分開處理。
  SDK 呼叫失敗時保留 `operation`、原始 `ngxResult`、`bridgeError` 和複製的 `diagnostic`。後續清理失敗可從 `suppressed` 查閱。
  NGX 的成功值是 1。`DlssResult.ngxSucceeded` 按 SDK 的失敗位元遮罩判定。勿將失敗幀或舊影像計入產生的幀。
