# 視窗呈現驗證器

這個 Windows x64 測試程式從 Windows.Graphics.Capture 取得 demo 視窗的合成畫面，再由 D3D11 讀回客戶區。D3D12 與 Vulkan 使用同一套判準。它不讀應用程式的交換鏈、GPU 內部貼圖或廠商回報的插幀數。觀測範圍是 WGC 交付的合成器樣本，無法量測面板掃描、光子延遲或顯示器實際更新次數。漏取的畫面不補算，應另對照 demo 的 SDK 狀態與平台呈現計數。

## 建置

從 Caelum 根目錄執行。需要 Windows SDK 的 C++/WinRT 標頭、x64 MSVC 工具鏈及 Clang，預設選用 Windows SDK 10.0.22621.0。實機擷取另需支援 Windows.Graphics.Capture、停用游標擷取，以及硬體 D3D11 裝置。

~~~powershell
.\demos\upscaling\presentation\build.ps1
.\demos\upscaling\presentation\build\window-trace.exe --self-test
~~~

建置腳本會先跑測試，再列出執行檔 SHA-256。`--self-test` 不開啟擷取，涵蓋兩種尺寸，包括普通呈現、2× 至 6× 的完整位置序列、錯誤倍數、漏掉中間位置、重複畫面、錯誤的開關標記、原始幀交叉淡化、靜態 UI 偏移、時間戳重複、漏幀號、重播、錯誤場景和樣本不足。

## 擷取協議

[WindowTrace.kt](../src/main/kotlin/net/echonolix/caelum/upscaling/WindowTrace.kt) 在完成第 103 幀後以子程序啟動。命令列格式為 `window-trace.exe <十進位 HWND> <全新輸出目錄> <首幀> <寬> <高> <off|on> [倍數]`。一般從第 104 幀開始。尺寸為調整後的 1280×720 或 960×540。固定使用可見、未最小化且帶 HUD 的視窗，期間不要移動、縮放或切換檢視。

1. 驗證器比對自己父程序的 PID、建立時間、存活狀態及指定頂層視窗的所有者。只對該 HWND 呼叫 `CreateForWindow`，停用游標並保留系統擷取提示。全程檢查視窗仍屬於同一個父程序。沒有顯示器或整個桌面的擷取路徑。
2. 從 DWM 與客戶區邊界算出正確的實體像素範圍。開啟擷取後 stdout 輸出一行 `READY`。stderr 的診斷另存至父層的 `trace-stderr.log`。
3. 父程序在每次 Present 前傳一行十進位 ID 並立即 flush，依次為 104 至 159。建議把應用提交速率限制在約 24 FPS，保留足夠的顯示更新機會。最後傳一行 `END`。驗證器再收集 300 毫秒後關閉擷取，儲存證據並從磁碟讀回重算。
4. 成功返回 0，環境、格式或通訊錯誤返回 2，證據未達判準返回 3。沒有完整觀測時不能判定插幀已顯示。

## 位置和 UI 判準

使用 [Scene.kt](../src/main/kotlin/net/echonolix/caelum/upscaling/scene/Scene.kt) 與 [upscaling.hlsl](../src/main/shaders/upscaling.hlsl) 定義的固定鏡頭。第 96 幀起紅色方塊正面中心從視窗寬度的 1/4 開始，每幀向右移動寬度的 1/96，到第 144 幀折返。以 `96 + (中心 X - 寬度 / 4) × 96 / 寬度` 反推位置所對應的連續幀號。第 104 至 144 幀含兩端共有 **41 個應用幀、40 個區間**。`appSubmissions` 記錄這一段的提交數。`presents.csv` 仍保留全部 56 次提交。第 145 幀開始方向反轉，折返後的位置與前段重疊，保留樣本但不參與計數。

- 在畫面高度的 42% 至 58% 取 9 條水平掃描線。由紅色正面的連續區段估計兩側邊界，取中心與寬度的中位數。正面理論寬度為 `高度 × √3 × 0.44 / 3.2`，容許寬度誤差 0.38 個移動步長。去掉最邊緣的兩次量測後，中心散布不得超過 0.28 步。這個檢查能排除兩張原始幀直接混合所造成的窄面。
- 與整數幀號相差至多 0.15 步才算原始位置。落在相鄰兩個已觀測原始位置之間、相位為 0.22 至 0.78 的畫面才可能算插幀。必須依時間順序看到兩端及其中間影像。相位差大於 0.16 才算另一個不同中間位置。這能接受 1/3、2/3 與 1/4、1/2、3/4 等位置。`intermediatePositions` 是總數，`bracketedIntervals` 是至少含一個中間位置的區間數。相同畫面重複擷取不增加這兩個計數。
- 獨立核對四角色塊、切鏡後的洋紅色標記，以及靜止 UI 的邊條、13 個刻度和間隙。排除一像素邊緣後，至少 97% 的取樣位置必須符合預定顏色或暗背景。實心 UI 與第一張有效樣本相比，每通道平均絕對差不超過 6/255。背景場景的移動不參與此差值。
- 要求應用 ID 連續、兩條時間線各自嚴格遞增、位置和提交時間相符，且折返前不得反向超過 0.18 步。子程序接收通知的時間有排程誤差，允許觀測比相近幀號的通知早 70 毫秒或晚 300 毫秒。至少三分之二的應用位置可見，無效前景幾何樣本最多 10%。UI 或方向標記異常直接失敗。
- `off` 對照組不得有符合上述條件的插幀。`on` 要求至少四個有完整兩端的插幀區間，而且實見原始位置與中間位置總和必須超過這段的應用提交數。這項計數證明有插幀，單靠它無法判斷倍率。
- 另用 `completeIntervals` 驗證完整的位置序列。對每個 n = 2 到 6，從整數位置開始，要求依次看到間隔 1/n 的每個位置直至下一個整數。容差為 0.06 步，重複幀不會前進，漏掉任一位置的區間不能算完整。固定倍率的線上測例至少要看到四個該倍率的完整區間，並在同段讀到相符的 SDK 計數。動態模式傳 0，倍率變化另對照逐幀 SDK 記錄。

## 證據與離線驗證

每次測試的 `presentation/` 目錄包括下列檔案。

| 檔名 | 內容 |
| --- | --- |
| `result.json` | 模式、判準結果、失敗原因，以及單向時段的各項計數。 |
| `presents.csv` | 父程序的 Present 前通知 ID 和子程序收到時的 QPC，換算成 100 ns。 |
| `samples.csv` | WGC 提供的 `SystemRelativeTime`，單位 100 ns，以及每張的中心、寬度、位置、UI 比對值和分類。 |
| `sample-序號.bmp` | 最多 12 張不同位置的完整客戶區擷取。序號可對照 CSV，影像為 24 位元 BGR、由上往下排列。 |
| `pixels.bin` | 離線重算使用的原始證據。含提交時間、所有樣本時間、每張的 9 條掃描線、完整 HUD 區域及 5 個標記像素，BGRA8 格式。 |

`--verify` 只讀 `pixels.bin`，重新計算位置、UI 與時間關係，在 stdout 列出 JSON，不修改證據。以下路徑替換為本次普通組和插幀組的資料夾。將兩者的模式對調應分別得到 exit 3。

~~~powershell
$tool = '.\demos\upscaling\presentation\build\window-trace.exe'
& $tool --verify '.\demos\upscaling\build\evidence\trace-control\d3d12\native\presentation' off
& $tool --verify '.\demos\upscaling\build\evidence\trace-xess\d3d12\xess\presentation' on 2
~~~

[verify-pair.ps1](verify-pair.ps1) 一次重播同尺寸、同起點的普通組和插幀組，並以相反模式再次執行兩份負測。它對照 `pixels.bin` 的時間戳與 `samples.csv`，檢查逐幀分類與原始像素重算的總數相符。輸出包含二進位資料的 SHA-256 與每個區間的中間位置數量分佈。例如 `"2": 15` 代表有 15 個相鄰原始位置區間各觀測到兩張不同的插幀。`-MinimumIntermediatePositions` 預設為 1，要求至少四個區間符合。改為 2 至 5 可分別檢查 3× 至 6× 的完整位置序列。實際顯示倍數仍需與同次 SDK 狀態一起判讀。

~~~powershell
$control = '.\demos\upscaling\build\evidence\trace-control\d3d12\native\presentation'
$generated = '.\demos\upscaling\build\evidence\trace-xess\d3d12\xess\presentation'
.\demos\upscaling\presentation\verify-pair.ps1 -Control $control -Generated $generated -MinimumIntermediatePositions 1
~~~
