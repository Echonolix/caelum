[CmdletBinding()]
param(
    [string]$WindowsSdkVersion = '10.0.22621.0',
    [string]$Compiler = 'clang++.exe'
)

$ErrorActionPreference = 'Stop'
$sdk = (Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows Kits\Installed Roots').KitsRoot10
$cppwinrt = Join-Path $sdk "Include\$WindowsSdkVersion\cppwinrt"
if (!(Test-Path -LiteralPath (Join-Path $cppwinrt 'winrt\Windows.Graphics.Capture.h'))) {
    throw "Missing C++/WinRT headers in $cppwinrt"
}
$build = Join-Path $PSScriptRoot 'build'
New-Item -ItemType Directory -Path $build -Force | Out-Null
$exe = Join-Path $build 'window-trace.exe'
$sources = 'window-trace.cpp','verification.cpp','evidence.cpp','synthetic.cpp' | ForEach-Object {
    Join-Path $PSScriptRoot $_
}
& $Compiler --target=x86_64-pc-windows-msvc -std=c++20 -O2 -Wall -Wextra -isystem $cppwinrt @sources -o $exe -lwindowsapp -ld3d11 -ldxgi -ldwmapi -luser32
if ($LASTEXITCODE -ne 0) { throw "window-trace build failed ($LASTEXITCODE)" }
& $exe --self-test
if ($LASTEXITCODE -ne 0) { throw "window-trace self-test failed ($LASTEXITCODE)" }
Get-FileHash -LiteralPath $exe -Algorithm SHA256
