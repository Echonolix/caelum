# SPDX-License-Identifier: Apache-2.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('bridge', 'probe', 'requirements', 'dlssd-requirements')][string]$Mode,
    [Parameter(Mandatory)][string]$OutDir,
    [Parameter(Mandatory)][string]$LlvmBin,
    [Parameter(Mandatory)][string]$Flags
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

foreach ($variable in @('CAELUM_DLSS_SDK', 'CAELUM_VULKAN_HEADERS')) {
    $directory = [Environment]::GetEnvironmentVariable($variable)
    if (!$directory -or ![IO.Path]::IsPathRooted($directory) -or !(Test-Path -LiteralPath $directory -PathType Container)) {
        throw "$variable must point at the absolute SDK directory. See dlss/README.md."
    }
}
$sdk = $env:CAELUM_DLSS_SDK
$vk = $env:CAELUM_VULKAN_HEADERS
$lib = Join-Path $sdk 'lib/Windows_x86_64/x64/nvsdk_ngx_d.lib'
foreach ($line in Get-Content -LiteralPath "$PSScriptRoot/upstream.sha256") {
    if ($line -notmatch '^([0-9a-f]{64})  (dlss/|vulkan/include/)(.+)$') { throw "Malformed pinned input $line" }
    $expected = $Matches[1]
    $base = if ($Matches[2] -eq 'dlss/') { $sdk } else { $vk }
    $file = Join-Path $base $Matches[3]
    if ($file.EndsWith('nvngx_dlss.dll') -and $Mode -ne 'requirements') { continue }
    if ($file.EndsWith('nvngx_dlssd.dll') -and $Mode -ne 'dlssd-requirements') { continue }
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing SDK input $file" }
    $sha = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($file)
    try {
        $actual = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '')
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    if ($actual -ne $expected) { throw "Wrong SDK file, architecture or unexpanded LFS pointer at $file. Expected $expected, got $actual." }
}

$cc = Join-Path $LlvmBin 'clang-cl.exe'
$clang = Join-Path $LlvmBin 'clang.exe'
$reader = Join-Path $LlvmBin 'llvm-readobj.exe'
$target = '--target=x86_64-pc-windows-msvc'
$common = @($target) + $Flags.Split(' ') + @("/I$PSScriptRoot/include", "/I$PSScriptRoot/src/main/cpp",
    "/I$sdk/include", "/I$vk")
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
Push-Location -LiteralPath $OutDir
try {
    & $cc --version
    if ($LASTEXITCODE) { throw "Missing clang-cl at $cc" }
    if ($Mode -eq 'bridge') {
        & $cc @common /LD /Fecaelum_dlss_ngx.dll "$PSScriptRoot/src/main/cpp/caelum_dlss_ngx.cpp" /link /Brepro $lib advapi32.lib user32.lib
        if ($LASTEXITCODE) { throw 'DLSS bridge compile or link failed.' }
        return
    }
    if ($Mode -in @('requirements', 'dlssd-requirements')) {
        $probe = "$Mode.exe"
        & $cc @common "/Fe$probe" "/Fo$Mode.obj" "$PSScriptRoot/src/test/cpp/requirements_probe.cpp" /link $lib caelum_dlss_ngx.lib advapi32.lib user32.lib dxgi.lib
        if ($LASTEXITCODE) { throw 'NGX requirements probe compile failed.' }
        $data = Join-Path $OutDir "$Mode-logs"
        New-Item -ItemType Directory -Force -Path $data | Out-Null
        $queries = & ".\$probe" $data "$sdk/lib/Windows_x86_64/rel" $Mode
        $status = $LASTEXITCODE
        $queries | Set-Content -Encoding Ascii "$Mode.txt"
        $queries
        if ($status) { throw 'NGX device requirements comparison failed.' }
        return
    }

    # Discover every declaration from the C compiler AST, independent of codegen-c.
    # The C++ translation unit queries each exact field and function type.
    $ast = & $clang $target -x c -Xclang -ast-dump -fsyntax-only "$PSScriptRoot/include/caelum_dlss_ngx.h"
    if ($LASTEXITCODE) { throw 'Clang did not parse the DLSS bridge header.' }
    $record = $null
    $declarations = foreach ($line in $ast) {
        if ($line -match 'RecordDecl .* struct (Cdl\w+) definition$') {
            $record = $Matches[1]
            "RECORD($record)"
        } elseif ($record -and $line -match "FieldDecl .* (\w+) '") {
            "FIELD($record, $($Matches[1]))"
        } elseif ($line -match "FunctionDecl .* (cdl_\w+) '") {
            $record = $null
            "FUNCTION($($Matches[1]))"
        } elseif ($line -match '(RecordDecl|EnumDecl) ') {
            $record = $null
        }
    }
    if (!$declarations) { throw 'Clang returned no C bridge declarations.' }
    $declarations | Set-Content -Encoding Ascii 'abi_declarations.inc'
    & $cc @common /I. /Feabi_probe.exe "$PSScriptRoot/src/test/cpp/abi_probe.cpp" /link $lib advapi32.lib user32.lib
    if ($LASTEXITCODE) { throw 'DLSS native ABI probe compile failed.' }
    $report = & '.\abi_probe.exe'
    if ($LASTEXITCODE) { throw 'DLSS native SDK conversion or ABI probe failed.' }
    $exports = & $reader --coff-exports 'caelum_dlss_ngx.dll'
    if ($LASTEXITCODE) { throw 'Could not inspect DLSS bridge exports.' }
    $report | Set-Content -Encoding Ascii 'abi.txt'
    $exports | ForEach-Object { if ($_ -match '^\s*Name: (.+)$') { $Matches[1] } } |
        Set-Content -Encoding Ascii 'symbols.txt'
} finally {
    Pop-Location
}
