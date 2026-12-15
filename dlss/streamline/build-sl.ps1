# SPDX-License-Identifier: Apache-2.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('bridge', 'probe')][string]$Mode,
    [Parameter(Mandatory)][string]$OutDir,
    [Parameter(Mandatory)][string]$LlvmBin,
    [Parameter(Mandatory)][string]$Flags
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$sdk = $env:CAELUM_STREAMLINE_SDK
if (!$sdk -or ![IO.Path]::IsPathRooted($sdk) -or !(Test-Path -LiteralPath $sdk -PathType Container)) {
    throw 'CAELUM_STREAMLINE_SDK must point to the absolute root of the production Streamline SDK.'
}
foreach ($line in Get-Content -LiteralPath "$PSScriptRoot/upstream.sha256") {
    if ($line -notmatch '^([0-9a-f]{64})  (.+)$') { throw "Malformed Streamline pin $line" }
    $expected = $Matches[1]
    $name = $Matches[2]
    if (!$name.StartsWith('include/') -and !($Mode -eq 'probe' -and $name -eq 'bin/x64/sl.interposer.dll')) { continue }
    $file = Join-Path $sdk $name
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing SDK file $file" }
    $sha = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($file)
    try {
        $actual = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '')
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    if ($actual -ne $expected) { throw "Wrong Streamline SDK $file. Expected $expected, received $actual." }
}

$target = '--target=x86_64-pc-windows-msvc'
$cc = Join-Path $LlvmBin 'clang-cl.exe'
$reader = Join-Path $LlvmBin 'llvm-readobj.exe'
$clang = Join-Path $LlvmBin 'clang.exe'
$common = @($target) + $Flags.Split(' ') + @("/I$PSScriptRoot/include", "/I$PSScriptRoot/src", "/I$sdk/include")
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Push-Location -LiteralPath $OutDir
try {
    & $cc --version
    if ($LASTEXITCODE) { throw 'clang-cl is required' }
    if ($Mode -eq 'bridge') {
        & $cc @common /LD /Fecaelum_dlss_sl.dll "$PSScriptRoot/src/caelum_dlss_sl.cpp" /link /Brepro
        if ($LASTEXITCODE) { throw 'Streamline bridge compile or link failed.' }
        return
    }
    $ast = & $clang $target -x c -Xclang -ast-dump -fsyntax-only "$PSScriptRoot/include/caelum_dlss_sl.h"
    if ($LASTEXITCODE) { throw 'Could not inspect Streamline C ABI.' }
    $record = $null
    $declarations = foreach ($line in $ast) {
        if ($line -match 'RecordDecl .* struct (Csl\w+) definition$') {
            $record = $Matches[1]
            "RECORD($record)"
        } elseif ($record -and $line -match "FieldDecl .* (\w+) '") {
            "FIELD($record, $($Matches[1]))"
        } elseif ($line -match "FunctionDecl .* (csl_\w+) '") {
            $record = $null
            "FUNCTION($($Matches[1]))"
        } elseif ($line -match '(RecordDecl|EnumDecl) ') {
            $record = $null
        }
    }
    if (!$declarations) { throw 'No Streamline declarations found.' }
    $declarations | Set-Content -Encoding Ascii 'sl_declarations.inc'
    & $cc @common /I. /Fesl_abi_probe.exe "$PSScriptRoot/test/sl_abi_probe.cpp" /link /Brepro
    if ($LASTEXITCODE) { throw 'Streamline SDK probe compile failed.' }
    $report = & '.\sl_abi_probe.exe'
    if ($LASTEXITCODE) { throw 'Streamline SDK conversion or ABI probe failed.' }
    $report | Set-Content -Encoding Ascii 'sl-abi.txt'
    foreach ($dll in @('caelum_dlss_sl.dll', "$sdk/bin/x64/sl.interposer.dll")) {
        $exports = & $reader --coff-exports $dll
        if ($LASTEXITCODE) { throw "Could not inspect $dll" }
        $output = if ($dll -eq 'caelum_dlss_sl.dll') { 'sl-symbols.txt' } else { 'sl-interposer.txt' }
        $exports | ForEach-Object { if ($_ -match '^\s*Name: (.+)$') { $Matches[1] } } | Set-Content -Encoding Ascii $output
    }
} finally {
    Pop-Location
}
