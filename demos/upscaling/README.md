# Caelum 超解析度、插幀和光線重建 demo

此專案不發布到 Maven。兩個入口用同一份 [HLSL](src/main/shaders/upscaling.hlsl) 和 [鏡頭序列](src/main/kotlin/net/echonolix/caelum/upscaling/scene/Scene.kt)，分別建立 Win32／D3D12 與 GLFW／Vulkan 的視窗、裝置、交換鏈和同步物件。以 Windows x86-64 和 JDK 24 為驗證目標。Vulkan 路徑使用 1.3 dynamic rendering。

## 準備

在 Caelum 根目錄開啟 PowerShell。沿用[根專案的建置要求](../../README.MD)，包括同層的 ktgen。示例以 Windows SDK 10.0.22621.0、MSVC、Clang 20、DXC 1.8.0.4907 和 GLFW 3.4 測過。要驗證所有原生 ABI，另需 LLVM 工具和 Python 3。

| 變數 | 內容 |
| --- | --- |
| CAELUM_DXC | dxc.exe 的路徑。預設查找 VULKAN_SDK 的 Bin 子目錄。只執行 demo 或 compileShaders 才需 DXC。 |
| CAELUM_GLFW_DLL | GLFW 3.4 Windows x64 的 glfw3.dll。只用於 Vulkan。 |
| CAELUM_VULKAN_HEADERS | Vulkan-Headers v1.4.365 的 include 目錄，供原生 ABI 探針及 NGX 橋接使用。 |
| CAELUM_XESS_SDK | [Intel](../../xess/UPSTREAM.md) SDK 根目錄，含 bin/libxess.dll。 |
| CAELUM_FSR_SDK | [AMD](../../fsr/UPSTREAM.md) SDK 根目錄，含 Kits/FidelityFX/signedbin 的 loader 和 upscaler。 |
| CAELUM_DLSS_SDK | [NVIDIA](../../dlss/UPSTREAM.md) SDK 根目錄，含 include 和 lib/Windows_x86_64。 |
| CAELUM_DLSS_BRIDGE | 自建的 caelum_dlss_ngx.dll 路徑，預設使用 dlss/build/native/windows-x86_64 下的產物。 |

可自行配置上述環境變數。也可以先閱讀各 SDK 的授權，再明確執行 [prepare-sdks.ps1](prepare-sdks.ps1)。它只取指定版本的必要輸入，核對 SHA-256 與廠商 DLL 的 Authenticode 簽章，預設寫到 Git 忽略的 .gradle/upscaling-sdks，並設定目前 PowerShell 程序的環境。Gradle 只讀取外部檔案。只想檢查快取可加 -VerifyOnly，只取一套可加 -Providers xess，D3D12 可加 -WithoutGlfw。

準備腳本需要 `curl.exe`。DLL、LIB 與 ZIP 支援 8 MiB 分段下載。網路中斷時以原參數重跑，可從 `.partial` 保留的位置繼續。若伺服器只支援完整回應，腳本會核對整檔。碰到 SHA-256 不符時，先確認來源與固定版，再移除錯誤訊息中指明的殘檔，勿直接更改清單或跳過檢查。

~~~powershell
.\demos\upscaling\prepare-sdks.ps1
.\gradlew.bat :caelum-dlss:buildNgxBridge
.\gradlew.bat :upscaling-demos:compileShaders
~~~

DXC 對 SceneVS、ScenePS、SceneMaskPS、DisplayPS 分別以 vs_6_0 或 ps_6_0 編成 DXIL，以及 Vulkan 1.2 目標的 SPIR-V。版本和雜湊在 build/shaders。兩個對照模式可在未安裝三家 SDK 的環境運行。獨立啟動不同廠商，讓 Vulkan 在建立 instance 和 device 前完成需求協商。

## 執行

~~~powershell
.\gradlew.bat :upscaling-demos:directxUpscaleDemo '-Pupscaler=native'
.\gradlew.bat :upscaling-demos:vulkanUpscaleDemo '-Pupscaler=bilinear' '-PdemoInput=1130x636'
.\gradlew.bat :upscaling-demos:directxUpscaleDemo '-Pupscaler=dlss' '-PdemoHidden=true' '-PdemoFrames=120' '-PdemoValidation=true'
.\gradlew.bat :upscaling-demos:vulkanUpscaleDemo '-Pupscaler=fsr' '-PdemoReactive=true' '-PdemoFrames=10' '-PdemoValidation=true'
.\gradlew.bat :upscaling-demos:upscaleSmoke '-PdemoValidation=true' '-PdemoHidden=true' '-PdemoFrames=120'
.\gradlew.bat :upscaling-demos:upscaleSmoke '-PdemoValidation=true' '-PdemoFrames=4' '-PdemoRepeat=2'
~~~

按數字鍵 1、2、3、4 查看輸出、線性輸入的顯示結果、運動向量和深度。Esc 或關窗退出。可見視窗標題顯示 GPU、演算法、模式和尺寸。選定 SDK 但缺少執行庫、裝置不支援或 API 失敗時，程序回傳非零。矩陣為每個後端和廠商建立獨立 JVM，保留其他組合的結果，單一子程序上限十分鐘。

| Gradle 屬性 | 說明 |
| --- | --- |
| upscaler | native、bilinear、xess、fsr、dlss。單一 demo 預設 native。矩陣固定測三家。 |
| demoHidden、demoFrames | 單一 demo 預設顯示至關窗。隱藏或矩陣預設 120 幀。 |
| demoOutput、demoInput | 初始輸出預設 1920x1080。只有 bilinear 接受固定的 demoInput。 |
| demoQuality | quality、balanced、performance。尺寸由各 SDK 查詢。 |
| demoAdapter | D3D12 可用 16 位十六進位 LUID。Vulkan 可用相同 LUID 或 32 位十六進位 UUID。預設優先高效能硬體。 |
| demoValidation | true 啟用 D3D12 debug layer 或 Khronos validation 與同步檢查。缺少要求的層時執行失敗。 |
| demoCapture | 預設 true。false 可只觀察視窗，此時不算完成回讀驗收。 |
| demoView | output、color、motion、depth，預設 output。 |
| demoRepeat | 同一 JVM 重新建立裝置及 SDK 的次數，預設 1。大於 1 需有幀數上限。 |
| demoRun | 證據目錄名，預設用時間和隨機後綴。已存在的測次不覆蓋。 |
| demoReactive | 僅供 FSR。off 省略遮罩。sdk 或 true 用合成前後色彩呼叫 SDK。material 由材質寫入 R8 遮罩。2.3.4 請用 material，SDK 自動遮罩在本機回讀全零。 |
| demoFsrVersion | 僅供 FSR。指定實際枚舉的版本名，例如 3.1.6。省略時由 loader 選擇。 |

## 低延遲與插幀

在根目錄使用相同的 PowerShell 工作階段。先核對各 SDK 的授權。選配安裝會多取 XeLL、XeSS-FG、AMD FG、Ray Regeneration、Anti-Lag 2、Streamline 正式套件與 DLSSD。可搭配 `-Providers` 限定廠商。安裝程式只在當前程序設定變數，另開終端機可用 `-IncludeOptional -VerifyOnly` 還原已驗證的路徑。

~~~powershell
.\demos\upscaling\prepare-sdks.ps1 -IncludeOptional
.\gradlew.bat :caelum-dlss:buildNgxBridge :caelum-dlss:buildStreamlineBridge :caelum-fsr:buildAntiLagBridge
.\demos\upscaling\presentation\build.ps1
~~~

自備 SDK 時，`CAELUM_STREAMLINE_SDK` 指到含有 `include` 和 `bin/x64` 的正式 2.14.16 根目錄。
`CAELUM_ANTILAG_SDK` 指到 [Anti-Lag 2](../../fsr/README.md) 的固定版本。也能以 `CAELUM_STREAMLINE_BRIDGE`、`CAELUM_ANTILAG_BRIDGE` 和 `CAELUM_WINDOW_TRACE` 覆寫本機產物。單獨 SR 不依賴這些檔案。

| 要測的功能 | demoLatency | demoFrameGeneration | 後端和要求 |
| --- | --- | --- | --- |
| [Reflex / PCL](../../dlss/streamline/README.md) | reflex | off | D3D12、Vulkan。選用 DLSS SR 時由 Streamline 管理同一次 NGX 初始化。 |
| [Anti-Lag 2](../../fsr/README.md) | antilag | off | D3D12 使用本機橋接，Vulkan 使用 VK_AMD_anti_lag。以 demoAdapter 選支援的 GPU。 |
| [XeLL](../../xess/README.md) | xell | off | 僅支援獨立 XeLL 的 Intel D3D12 裝置。其他 GPU 需與 XeSS-FG 聯用。 |
| DLSS-G | reflex | dlss | D3D12、Vulkan。程式建立裝置前載入 interposer。 |
| FSR Frame Generation | off 或 antilag | fsr | D3D12、Vulkan。使用替換交換鏈，Vulkan 需要同族的四條獨立 queue。 |
| XeSS-FG | xell | xess | D3D12。先設定 XeLL，再初始化代理交換鏈。 |

`upscaler` 獨立選擇 SR。下例分別測量原生解析度的 Reflex 路徑，以及 SR 配合相同廠商的插幀。每次執行建立新程序，避免不同 interposer 共用裝置。

~~~powershell
$dx = ':upscaling-demos:directxUpscaleDemo'
$vk = ':upscaling-demos:vulkanUpscaleDemo'
$events = @('-PdemoFrames=160', '-PdemoToggle=true', '-PdemoValidation=true')
.\gradlew.bat $vk '-Pupscaler=native' '-PdemoLatency=reflex' @events
.\gradlew.bat $dx '-Pupscaler=xess' '-PdemoLatency=xell' '-PdemoFrameGeneration=xess' @events
.\gradlew.bat $dx '-Pupscaler=fsr' '-PdemoFrameGeneration=fsr' @events
.\gradlew.bat $dx '-Pupscaler=dlss' '-PdemoLatency=reflex' '-PdemoFrameGeneration=dlss' @events
~~~

- `demoToggle=true` 讓第 0–15、56–71、90–103 幀關閉功能。插幀模式會在 56–63 暫停物件與鏡頭，顯示選單，64 切鏡。場景重建時先等候舊的 GPU 工作，清退標記，再切換資源。單獨 `demoHud=true` 可測試分層與合成。
- `demoInterpolated` 是每個原始幀要插入的張數，預設 1。2 到 5 分別要求 3× 至 6×，依硬體及 SDK 回報的上限決定能否建立。只支援 2× 的 FSR 會拒絕更高設定。
- D3D12 DLSS-G 可指定 `demoDynamicFps=120`。此時保留 `demoInterpolated` 預設值。以 `demoRasterGrid=88` 可增加真實的空間超採樣負載，以 `demoReflexFps=40` 設定 Reflex 的應用幀率上限。先在低負載驗證硬體能力，確認 GPU 能承受後再增加 rasterGrid。
- [時間線](src/main/kotlin/net/echonolix/caelum/upscaling/Timeline.kt) 逐幀檢查 sleep、模擬、輸入、提交、呈現與 frame ID，也記錄 GPU timestamp。兩組在途資源經各自的 fence 回收。Vulkan SDK 反應遮罩有額外的上一幀等待，詳見 [FSR](../../fsr/README.md#反應遮罩)。CPU 與 GPU 的時鐘沒有共同原點，這些資料無法量出輸入到面板的延遲。
- Vulkan 的 [DLSS-G](../../dlss/streamline/README.md#雙後端驗證) 與 [FSR FG](../../fsr/README.md#選配幀生成) 有已知的圖形驗證錯誤。請開啟 `demoValidation=true` 並檢查 `validation.log`，即使視窗已顯示中間畫面也要核對同步與資源釋放。

### 驗證可見插幀

`demoTrace=true` 啟動 [Windows.Graphics.Capture 子程序](presentation/README.md)，只取父程序自己的視窗。要保持視窗可見且有焦點。
可見的 DLSS-G 測次會在啟動時向 Windows [請求一次前景](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setforegroundwindow)。系統可能拒絕請求。測次只比對[前景視窗](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getforegroundwindow)是否為自己的視窗。失焦時 Streamline 可能回報成功卻暫停插幀。可查 `run.json` 內的 `foregroundRequest`、`generation.foregroundWhileEnabled` 和各幀的 `reports.windowFocused`。

此模式固定 160 幀、輸出檢視及 `demoCapture=false`。另跑預設的浮點影像回讀以檢查 SR。下例可將兩個入口一同換成 Vulkan，並使用對應功能參數。測次名稱必須尚未使用。

~~~powershell
$dx = ':upscaling-demos:directxUpscaleDemo'
$trace = @('-PdemoTrace=true', '-PdemoValidation=true')
.\gradlew.bat $dx '-Pupscaler=native' '-PdemoRun=trace-control' @trace
.\gradlew.bat $dx '-Pupscaler=xess' '-PdemoLatency=xell' '-PdemoFrameGeneration=xess' '-PdemoRun=trace-xess' @trace
$e = '.\demos\upscaling\build\evidence'
.\demos\upscaling\presentation\verify-pair.ps1 -Control "$e/trace-control/d3d12/native/presentation" -Generated "$e/trace-xess/d3d12/xess/presentation" -MinimumIntermediatePositions 1
~~~

取第 104–144 幀的 41 個原始位置，追蹤其間物件位置及獨立 UI。固定倍率要求至少四個完整區間，`-MinimumIntermediatePositions` 對應 `demoInterpolated`。
同時核對 `run.json` 中的 `generation`、`independentCaptureVerified` 與 `graphicsValidationPassed`，以及逐幀的 `reports`。系統擷取能證明合成器取得中間畫面，無法據此宣稱面板刷新次數。

## 光線重建與降噪

兩個後端用同一份 [rays.hlsl](src/main/shaders/rays.hlsl)。以 [13 個場景實例](src/main/kotlin/net/echonolix/caelum/upscaling/scene/RayScene.kt) 建立 BLAS 和 TLAS。D3D12 需要 DXR 1.1，Vulkan 需要 KHR ray query、加速結構和 buffer device address。
兩套 API 的 instance descriptor 以 64 bytes 寫入，含兩個 24/8 位元欄位。此處採專用寫入器，避開目前 Vulkan 生成器把 bitfield 當成獨立成員的布局。原生 [SDK 探針](src/test/cpp/ray_instance.cpp) 比對實際 bytes。

~~~powershell
$dx = ':upscaling-demos:directxUpscaleDemo'
$vk = ':upscaling-demos:vulkanUpscaleDemo'
$ray = @('-PdemoFrames=120', '-PdemoHidden=true', '-PdemoValidation=true', '-PdemoReferenceSamples=64')
.\gradlew.bat $dx '-Pupscaler=native' '-PdemoRay=raw' @ray
.\gradlew.bat $vk '-Pupscaler=native' '-PdemoRay=raw' @ray
.\gradlew.bat $dx '-Pupscaler=dlss' '-PdemoRay=dlssd' @ray
.\gradlew.bat $vk '-Pupscaler=dlss' '-PdemoRay=dlssd' @ray
.\gradlew.bat $dx '-Pupscaler=native' '-PdemoRay=fsr' @ray
.\gradlew.bat $dx '-Pupscaler=fsr' '-PdemoRay=fsr' @ray
~~~

- `raw` 作為原始雜訊對照。每個測例還會直接將本次送入 SDK 的單樣本輸入和同鏡頭、同曝光的獨立高採樣參考對齊。參考預設 64 samples，允許 16–256。
- `dlssd` 使用 NGX DLUnified 一次輸出目標解析度。傳入 diffuse 與 specular albedo、打包 roughness 的 normal、specular hit distance、深度、MV、矩陣、曝光與 jitter。demo 的 `demoRayPreset` 預設 E，另可指定 default、D 或 F。詳見 [DLSSD 測試限制](../../dlss/README.md#光線重建)。
- `fsr` 只在 D3D12 使用 Ray Regeneration 的間接鏡面反射訊號，先以 native 單獨降噪，再選 fsr 將合成結果交給 SR。需支援的硬體、驅動及 denoiser provider。兩種模式均會在無 provider 時回報 UNSUPPORTED。
- 光追測試和低延遲、插幀、額外 HUD 各自獨立。`run.json` 的 `rayChecks` 記 19 組採樣的誤差、靜態區時間變異、邊緣偏移、殘影和切鏡洩漏量。[驗證器](src/main/kotlin/net/echonolix/caelum/upscaling/RayVerifier.kt) 要求重建的時間變異不超過原始值的 90%，逐項攔截輸入直通、過度模糊、錯誤的歷史等情況。短測缺少完整序列時只能提供部分證據。

## 判讀

每幀場景先輸出線性 RGBA16F、RG16F 和 D32。左上是原點，運動向量使用不含抖動的上一幀投影減去當前投影，單位為輸入像素。曝光固定為 1。著色器以像素中心減去投影抖動得到取樣點，在顯示 pass 才進行色調映射。D3D12 使用 GetCopyableFootprints 的 row pitch。Vulkan 用同調的 host-visible buffer，等相應 fence 後才讀取。Vulkan 的 FSR SR 輸出使用 RGBA32F，SDK 產生的遮罩先寫 R32F 再轉 R8_UNORM。其他路徑的 SR 輸出使用 RGBA16F。詳見 [AMD 內部影像格式警告](../../fsr/README.md#已觀察到的-vulkan-格式警告)。

預設 120 幀從靜止開始，第 32 幀方塊向右移動，48 幀起鏡頭平移，64 幀切鏡，80 幀改為 Balanced，96 幀改到 1280×720。預期重設為 0、64、80、96。短測、停用回讀及非預設選項請分開判讀。

每個組合在 build/evidence/測次/後端/模式 下存放 run.json、frames.jsonl、checks.json、validation.log 和 images。矩陣另存 matrix.json。run.json 的 `completeSequence` 標示是否跑完預設輸出和品質的 120 幀回讀。確認 `graphicsValidationChecked`、`graphicsValidationPassed`、警告、驅動和實際 provider，並核對 `sourceHash`、`caelumJars`、`shaders` 與各 DLL 的 `fileVersion`、雜湊。缺少版本資源時 fileVersion 為 null。沒有廠商模型版本查詢時，只記錄可確認的檔案與執行狀態。

`PASS` 表示這次要求的檢查已經完成。短測或關閉驗證層各自只代表該設定。`UNSUPPORTED` 表示裝置或 provider 不支援，`BLOCKED` 表示缺少載入或診斷環境，`FAIL` 表示執行或判定失敗。開始時先記 `NOT_RUN`，若程序中斷，不能將該資料夾當成已完成的測次。

[驗證器](src/main/kotlin/net/echonolix/caelum/upscaling/Verifier.kt) 掃描浮點輸出的有限值與清除哨兵，核對角落、前後景深度、物件位置、靜止與移動區、切鏡色塊和顯示映射。比較取樣時以 CPU 獨立雙線性過濾作對照。容差包括中心 MV 0.025 輸入像素、深度 0.0002、每個顯示通道 3/255。欄杆區的綠通道平均絕對差必須大於 0.0008，用來拒絕以雙線性代替 SDK 的結果。這些門檻不衡量不同廠商的畫質排名。

## 生成、ABI 與消費者

~~~powershell
.\gradlew.bat :caelum-xess:test :caelum-fsr:test :caelum-dlss:test :upscaling-demos:test
.\gradlew.bat :caelum-xess:verifyUpstreamAbi :caelum-fsr:verifyUpstreamAbi :caelum-dlss:verifyUpstreamAbi :caelum-dlss:verifyNgxRequirements
.\demos\upscaling\verify-distribution.ps1

# 已安裝選配套件後的附加驗證
.\gradlew.bat :caelum-vulkan:test :upscaling-demos:verifyRayInstanceAbi
.\gradlew.bat :caelum-xess:verifyXellAbi :caelum-xess:verifyXefgAbi
.\gradlew.bat :caelum-fsr:verifyAntiLagAbi :caelum-fsr:verifyFrameGenerationAbi :caelum-fsr:verifyDenoiserAbi
.\gradlew.bat :caelum-dlss:verifyDlssdRequirements :caelum-dlss:verifyStreamlineAbi :caelum-dlss:verifyStreamlineStartup
.\demos\upscaling\verify-distribution.ps1 -IncludeOptional
~~~

`verify-distribution.ps1` 把必要模組和 BOM 寫入新建的本機檔案儲存庫，檢查 JAR、來源 JAR、POM、Gradle metadata、授權與雜湊，然後用[獨立 Kotlin 消費者](consumer/build.gradle.kts) 分別驗證單一模組和三個模組共存。加 `-IncludeOptional` 會再驗證 XeLL、XeSS-FG、FG 與 denoiser DLL、DLSSD 需求和 Streamline 外掛。可傳 -Repository 指向既有候選目錄，並加 -InspectOnly 只檢查封裝。這些命令不發送至外部倉庫。
