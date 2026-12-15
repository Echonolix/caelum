# DLSS SR 與 Ray Reconstruction 的輸入與驗證基線

| 輸入 | 使用的版本和責任 |
| --- | --- |
| [DLSS SDK v310.9.16](https://github.com/NVIDIA/DLSS/tree/9981c6350dc58c0ce21f024fd65e31e851c31689) | NVIDIA commit `9981c6350dc58c0ce21f024fd65e31e851c31689`。編譯用 `NVSDK_NGX_Version_API = 0x15`，與 SDK 發行號分開。 |
| [NGX headers](https://github.com/NVIDIA/DLSS/tree/9981c6350dc58c0ce21f024fd65e31e851c31689/include) | `nvsdk_ngx_helpers.h` 和 `nvsdk_ngx_helpers_vk.h` 引用核心、Vulkan、參數、D3D 及 CUDA helper，另加入 `nvsdk_ngx_helpers_dlssd_d3d.h`、`nvsdk_ngx_helpers_dlssd_vk.h`、`nvsdk_ngx_defs_dlssd.h` 和 `nvsdk_ngx_params_dlssd.h`，共 13 份 NVIDIA 標頭。未啟用 CUDA 入口。 |
| [Windows x64 NGX](https://github.com/NVIDIA/DLSS/blob/9981c6350dc58c0ce21f024fd65e31e851c31689/lib/Windows_x86_64/x64/nvsdk_ngx_d.lib) | 4,090,658 bytes，Git blob `0ce76bb837102e2c695e89eb1a3d3317811feadf`。`llvm-readobj --coff-directives` 顯示 `MSVCRT`，`llvm-nm` 確認同一份 library 包含 D3D12 與 Vulkan 入口。 |
| [DLSS SR feature](https://github.com/NVIDIA/DLSS/blob/9981c6350dc58c0ce21f024fd65e31e851c31689/lib/Windows_x86_64/rel/nvngx_dlss.dll) | 58,956,912 bytes，Git blob `23c4672e4a31ef303e8f98ff4f0d146bd1718ccf`。x64 PE，檔案與產品版本 `310.9.16.0`。Windows Authenticode 驗證有效，NVIDIA Corporation 簽署，憑證 SHA-1 指紋 `7B7B0B6697AFB438CF6F65A155F00E86676FB186`。 |
| [Ray Reconstruction feature](https://github.com/NVIDIA/DLSS/blob/9981c6350dc58c0ce21f024fd65e31e851c31689/lib/Windows_x86_64/rel/nvngx_dlssd.dll) | 48,343,664 bytes，Git blob `36efb7890a7f5754935647c6b3510e21a096512f`。已核對正式版 x64 檔案的 NVIDIA Authenticode 簽章。 |
| [Streamline v2.14.16](streamline/README.md) | 另以 [streamline/upstream.sha256](streamline/upstream.sha256) 固定 production SDK 與相容外掛。該橋接不依賴 NGX 靜態庫。 |
| [Vulkan-Headers v1.4.365](https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.4.365/include) | `vulkan.h`、`vulkan_core.h`、`vk_platform.h` 與 12 個 `vk_video` 引入檔。原生編譯斷言 `VK_HEADER_VERSION == 365`。 |
| [NVIDIA RTX SDKs License](https://github.com/NVIDIA/DLSS/blob/9981c6350dc58c0ce21f024fd65e31e851c31689/LICENSE.txt) | 上游 `LICENSE.txt` SHA-256 為 `d4216e39ebef5f9b50a6712ebb37beeb5379862a67733a9999c651f21592aaf0`。SDK、LIB、DLL、linked bridge 均在 Maven 之外，見 [NOTICE](NOTICE.md)。 |

[upstream.sha256](upstream.sha256) 逐檔記錄原生編譯器 `/showIncludes` 得到的 NVIDIA 和 Vulkan 直接與間接標頭、靜態庫及正式 feature DLL。
`dlss/` 相對於 `CAELUM_DLSS_SDK`，`vulkan/include/` 相對於 `CAELUM_VULKAN_HEADERS`。保留上游檔案的原始換行與二進位內容。
[建置腳本](build-ngx.ps1) 在原生任務執行前核對 headers 和 LIB，`verifyNgxRequirements` 和 `verifyDlssdRequirements` 再分別核對 SR 和 RR feature DLL。錯誤架構、混版檔案及 Git LFS 指標會因內容不符而拒絕。
日常 Kotlin 編譯和 CPU 單測未讀取這些外部文件。應用可自行管理部署時的 feature DLL，NGX 的最終模型與驅動實作版本無法由 SDK tag 推定。

## 可重建性

- [標頭](include/caelum_dlss_ngx.h) 是自有的 C ABI 2，沒有 NVIDIA header 副本。`CAELUM_DLSS_CODEGEN=1` 僅保留資料結構和整數常數供 `codegen-c` 生成，函式由每個 DLL 的 FFM table 負責。
- 原生範圍為 `x86_64-pc-windows-msvc`。驗證環境為 LLVM/clang-cl 20.1.4、Visual Studio 2022 MSVC 14.43.34808、Windows SDK 10.0.22621.0、JDK 24.0.1、Gradle 9.8.1 與相鄰 `ktgen` commit `8debdc35341466ed9178407649e6fdc3a88089c8`。
- `/std:c++17 /MD /O2 /EHsc /W4 /Brepro /DNOMINMAX /DWIN32_LEAN_AND_MEAN /DNDEBUG`，橋接結合 `/LD` 和 `/link /Brepro`。建置 `caelum_dlss_ngx.cpp` 時定義 `CDL_BUILD`，以 `nvsdk_ngx_d.lib`、`advapi32.lib` 和 `user32.lib` 連結。實體裝置需求對照另用 `dxgi.lib` 與 bridge import library。
- DLL 依賴 Windows 系統庫、Universal CRT、`MSVCP140.dll` 和 `VCRUNTIME140.dll`。NGX SDK 由靜態庫連入，驅動和 feature 由 NGX 尋找。鎖使用 Windows SRWLOCK，以相容 JDK 24 進程可能預先載入的舊 MSVC runtime。
- 此組工具下 Gradle 建置的第 2 版 NGX bridge 的 SHA-256 為 `ee3495a66f58fb8eb2676c0cdcdf06b6db910f7d8fa0c5b2878051f05d03a2d0`。不同編譯器、系統庫或來源的重建需另記實際雜湊。

## 驗證邊界

`verifyUpstreamAbi` 先用 Clang C AST 擷取完整欄位與函式清單，產生的清單僅存在本機 build 目錄。
[C++ probe](src/test/cpp/abi_probe.cpp) 直接包含原始 NVIDIA 標頭，用目標編譯器取得欄位實際型別、布局、函式 carrier、NGX 常數及轉換結果。
[Kotlin 對照](src/test/kotlin/net/echonolix/caelum/dlss/DlssUpstreamTest.kt) 讀取 C 產生的兩筆非對稱、高位元樣本，按每個 getter 檢查，另以每個 setter 寫回後再由 C 讀取。
故意移除欄位或匯出、更改欄位符號、大小、偏移與 ADDRESS descriptor 的副本都必須失敗。這條路徑亦會真實載入、關閉再載入 DLL 並呼叫已保護的錯誤入口。

[裝置需求探針](src/test/cpp/requirements_probe.cpp) 在同一個 adapter 或 physical device 上，比對直接呼叫 SDK 和透過 bridge 查詢 SR、RR 時的支援旗標與原始回傳值。
Vulkan 另比對 instance 和 device extension 的數量、順序及名稱。實際渲染與獨立消費者的驗證方式見 [demo 說明](../demos/upscaling/README.md)。
