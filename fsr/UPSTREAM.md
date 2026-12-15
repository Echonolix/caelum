# AMD FSR 輸入與重建

## 固定版本

- 來源是 [GPUOpen-LibrariesAndSDKs/FidelityFX-SDK v2.4.0](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/tree/7539ae8b6568ad29ed78a753404351daf3b5cca7)，commit `7539ae8b6568ad29ed78a753404351daf3b5cca7`。`CAELUM_FSR_SDK` 指向含有 `Kits/FidelityFX` 的目錄。使用含真正 Git LFS 二進位內容的 SDK。
- [upstream.sha256](upstream.sha256) 固定 `Kits/FidelityFX` 下六份標頭和四個 Windows x64 DLL 的原始位元組。兩個 loader 各自配對同目錄的 upscaler。四個檔案的 Authenticode 狀態均為 `Valid`，簽署者為 `CN=Advanced Micro Devices, O=Advanced Micro Devices, S=California, C=US`，憑證指紋為 `33D35682079E201671B738B7209B4586103BC271`。這是固定檔案時的檢查。載入時比對這四份已知簽章檔案中所選一對的 SHA-256。
- [Vulkan-Headers v1.4.365](https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.4.365/include) 的 `include` 路徑傳至 `CAELUM_VULKAN_HEADERS`。[vulkan.sha256](vulkan.sha256) 固定原生探針實際納入的 `vulkan` 和 `vk_video` 標頭。
- 本次驗證使用 JDK 24.0.1、Kotlin 2.4.21、Gradle 9.8.1、同層 `ktgen` commit `8debdc35341466ed9178407649e6fdc3a88089c8`、Clang/LLVM 20.1.4 的 `x86_64-pc-windows-msvc` 目標、MSVC 14.43.34808、Windows SDK 10.0.22621.0 和 Python 3.13。沒有連結 AMD 匯入庫，沒有內附 AMD 執行庫。

## 授權

[AMD 的版本授權清單](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/7539ae8b6568ad29ed78a753404351daf3b5cca7/docs/license.md#L403-L412) 及 [upscaler 條目](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/7539ae8b6568ad29ed78a753404351daf3b5cca7/docs/license.md#L707-L708) 列出六份標頭，各標頭包含 [MIT 文字](LICENSE-AMD.txt)。生成用輸入、常數和格式映射保留這份聲明。AMD DLL 另依該 SDK 的二進位條款取得和使用。本模組只分發 Kotlin 綁定、可重建的規範化輸入和必要聲明。

## 規範化

在倉庫根目錄設定兩個 SDK 環境變數後，執行 `py -3 fsr/tools/normalize.py`。此步只用於版本更新和檢查。日常建置直接讀取固定的 [caelum_fsr.h](include/caelum_fsr.h)。

1. [normalize.py](tools/normalize.py) 先檢查標頭雜湊。它只取 SR 所需的 C 宣告，展開通用 header alias，將 Windows 單位元組 bool 寫成 `uint8_t`，並把三個匿名 union 各保留為一個 `uint32_t` 儲存欄位。`codegen-c` 目前會把獨立 typedef union 的欄位串接成 struct，因此第二個名稱和具重疊 layout 的 `NUnion` view 在本模組提供。
2. 透過 `clang++ -std=c++17 -fsyntax-only -Xclang -ast-dump=json` 取得 SDK 巨集、列舉和 DXGI / VkFormat 常數。`FfxConstants.kt` 保留 unsigned 32 位旗標和 64 位 descriptor type，`FfxFormats.kt` 保留原始 inline switch 的分組。API 版本取自 `FFX_UPSCALER_VERSION`。兩個後端同名的資源配置 callback typedef 簽名不同，僅在共同讀取時局部改名 Vulkan 的兩個 typedef。
3. `:caelum-fsr:ktgen` 使用倉庫的 `codegen-c`。DLL 原型放在 `CAELUM_NATIVE_PROTOTYPES` 條件區段下，交給 `FsrFunctions` 使用精確的 FFM `ADDRESS` 和每個 DLL 自己的函式表。`clang -DCAELUM_NATIVE_PROTOTYPES -fsyntax-only fsr/include/caelum_fsr.h` 可另查原型。程序不建立全域 `GlobalFuncs`。函式位址和外部裝置物件只在結構中以指標儲存，呼叫時用 [SURFACE](SURFACE.md) 中的 FFM descriptor 或現有 Caelum 物件。

## 選配 Frame Generation

[framegeneration.sha256](framegeneration.sha256) 固定同一份 SDK 的四份 `framegeneration/include` 標頭與兩個額外的 `signedbin/amd_fidelityfx_framegeneration_*.dll`。兩份額外 PE 的 Authenticode 均為 `Valid`，AMD 憑證指紋同上。共用 API 標頭及 loader 從 `upstream.sha256` 取得。毋須提供 upscaler 二進位。

以 `py -3 fsr/tools/normalize_fg.py` 從這些原始輸入重建 [規範化宣告](include/framegeneration.h)、常數和 descriptor 標籤。兩後端有同名的 queue 配置鍵，Clang 合併讀入時局部改名，生成的 Kotlin 列舉分屬兩類。Vulkan 的 `VkSwapchainCreateInfoKHR` 以值嵌入，FFX 區域 view 由固定 `vulkan_core.h` 萃取並保留 [Khronos MIT](LICENSE-VULKAN.txt)。物件層接受原有 Caelum 型別。

`:caelum-fsr:verifyFrameGenerationAbi` 對原始頭執行 `probe.py --frame-generation`，另產生 `build/fg-abi`。核對兩後端簽署檔、42 個記錄的 233 個欄位、7 個列舉和 52 個常數。`fg_witness.cpp` 只使用原始 SDK 宣告，從原生執行緒觸發 FFM dispatch 與 UI 回呼，檢查兩套版本鏈、錯誤轉譯、隊列、部分函式表失敗、換鏈、重建和釋放。這些受控資料不送往 GPU。

## 選配 Ray Regeneration

[denoiser.sha256](denoiser.sha256) 固定 [原始 D3D12 denoiser 標頭](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/7539ae8b6568ad29ed78a753404351daf3b5cca7/Kits/FidelityFX/denoisers/include/ffx_denoiser.h) 與 `signedbin/amd_fidelityfx_denoiser_dx12.dll`。該 PE 的 Authenticode 為 `Valid`，AMD 憑證指紋同上。共用 D3D12 標頭和 loader 由 `upstream.sha256` 固定。

設定 `CAELUM_FSR_SDK` 後執行 `py -3 fsr/tools/normalize_denoiser.py` 可重建 [規範化宣告](include/denoiser.h) 和常數。`:caelum-fsr:verifyDenoiserAbi` 不需要 Vulkan-Headers。探針使用 SDK 原始宣告編譯 D3D12 目標，核對 18 個記錄、72 個成員、5 個列舉、19 個常數與兩份已簽署 PE 的匯出。`build/denoiser-abi` 包含程式、依賴清單、雜湊、原生 layout 和測試 DLL。`denoiser_witness.cpp` 只驗證輸入、生命週期和 ABI，不能據此推定硬體支援或影像品質。

## 選配 Anti-Lag 2

[AMD 官方 AntiLag2-SDK v2.0.0a](https://github.com/GPUOpen-LibrariesAndSDKs/AntiLag2-SDK/tree/390aa4a8c8655d0ae6e90079db2c85e103a96da3) 的 `ffx_antilag2_dx12.h`、`README.md`、`LICENSE.txt` 三個原始檔由 [antilag.sha256](antilag.sha256) 固定。`CAELUM_ANTILAG_SDK` 指向三者所在目錄。授權見 [LICENSE-ANTILAG2.txt](LICENSE-ANTILAG2.txt)。[建置程式](tools/build_antilag.py) 先核對 SHA-256，再用 Windows x64 `clang++ -std=c++17 -m64 -O2 -shared` 編譯小型 C ABI [適配層](src/main/cpp/caelum_antilag2.cpp)。JAR 不含廠商 SDK 或原生二進位。

`verifyAntiLagAbi` 的 [獨立探針](src/test/cpp/antilag.cpp) 僅讀原始 SDK、Windows SDK 和上述固定 Vulkan-Headers，驗證五個 AMD 函式、C++ context、Vulkan PFN、列舉、結構與標籤。另載入本機建置的 DLL，確認六個入口與錯誤 HRESULT。硬體支援、實際功能與端到端延遲仍須分別量測。

## 獨立 ABI 驗證

`:caelum-fsr:verifyUpstreamAbi` 由 [probe.py](src/test/cpp/probe.py) 直接包含原始 SDK，不讀規範化 C 輸入來計算期望 layout。Clang AST 選出原始成員和順序，包括匿名 union。`clang++ -std=c++17 -MD -MF abi-dependencies.d` 編譯 [ABI 探針](src/test/cpp/abi_probe.cpp)，再用 `-shared` 編譯兩個不同哨兵的 [測試 DLL](src/test/cpp/witness.cpp)。`llvm-readobj --file-headers --coff-exports` 讀四個實際 PE。這些本機產物均留在 `fsr/build/abi`。

- `abi-dependencies.d` 與 `abi-dependencies.sha256` 記下實際納入的直接和間接檔案，包括 Windows、D3D12、DXGI、Vulkan、FFX 和工具鏈標頭。`functions.json` 記下五個原始匯出宣告。
- `records.inc` 和 `oracle.txt` 記錄實際編譯器結果。Kotlin 測試核對生成類別中的欄位、layout、accessor、符號、巨集與 callback，測試錯誤 offset、遺漏欄位、同寬錯符號、錯 union 大小和缺少匯出的副本。
- `build/test-results/test` 與 `build/test-results/verifyUpstreamAbi` 分別提供無 SDK 單測與目標原生驗證。受控 DLL 不送出 GPU 命令，實際 GPU 結果由 demo 證據提供。
