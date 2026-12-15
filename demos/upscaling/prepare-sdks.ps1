# SPDX-License-Identifier: Apache-2.0
# Optional explicit SDK acquisition. No Gradle build downloads SDK files.
[CmdletBinding()]
param(
    [string]$Cache = "$PSScriptRoot/../../.gradle/upscaling-sdks",
    [ValidateSet('xess','fsr','dlss')][string[]]$Providers = @('xess','fsr','dlss'),
    [switch]$IncludeOptional,
    [switch]$VerifyOnly,
    [switch]$WithoutGlfw
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$Cache = [IO.Path]::GetFullPath($Cache)
$origins = @{
    xess = 'intel/xess/8fe81bdbbaf00b3c1b733fd0d830c333dc84e6f0'
    fsr = 'GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/7539ae8b6568ad29ed78a753404351daf3b5cca7'
    dlss = 'NVIDIA/DLSS/9981c6350dc58c0ce21f024fd65e31e851c31689'
    vulkan = 'KhronosGroup/Vulkan-Headers/v1.4.365'
    antilag = 'GPUOpen-LibrariesAndSDKs/AntiLag2-SDK/390aa4a8c8655d0ae6e90079db2c85e103a96da3'
}

function Receive-SdkBinary([string]$Uri, [string]$Temporary) {
    # Some networks truncate multi-megabyte responses. Append only complete, contiguous ranges.
    $offset = if (Test-Path -LiteralPath $Temporary) { (Get-Item -LiteralPath $Temporary).Length } else { 0L }
    $chunk = "$Temporary.chunk"
    $headers = "$Temporary.headers"
    try {
        do {
            $end = $offset + 8MB - 1
            $status = & curl.exe --fail --location --silent --show-error --retry 4 --connect-timeout 30 --max-time 900 `
                --range "$offset-$end" --dump-header $headers --write-out '%{http_code}' --output $chunk $Uri
            if ($LASTEXITCODE) { throw "Download failed for $Uri at $offset, retry to resume" }
            if ($status -eq '200') {
                # The server returned the entire object instead of a range.
                [IO.File]::Copy($chunk, $Temporary, $true)
                return
            }
            $range = Get-Content -LiteralPath $headers | Where-Object { $_ -match '^Content-Range:' } | Select-Object -Last 1
            if ($status -ne '206' -or !$range -or $range -notmatch '^Content-Range:\s*bytes (\d+)-(\d+)/(\d+)\s*$') {
                throw "Invalid HTTP range for $Uri at $offset"
            }
            $last = [long]$Matches[2]
            $total = [long]$Matches[3]
            $length = (Get-Item -LiteralPath $chunk).Length
            if ([long]$Matches[1] -ne $offset -or $last -gt $end -or $last -ge $total -or
                    $length -eq 0 -or $length -ne $last - $offset + 1) {
                throw "Incomplete or out-of-order data for $Uri at $offset ($range)"
            }
            $stream = [IO.File]::Open($Temporary, [IO.FileMode]::Append, [IO.FileAccess]::Write)
            try {
                if ($stream.Length -ne $offset) { throw "Concurrent update to $Temporary" }
                $stream.Write([IO.File]::ReadAllBytes($chunk), 0, $length)
            } finally { $stream.Dispose() }
            $offset = $last + 1
        } while ($offset -lt $total)
    } finally {
        [IO.File]::Delete($chunk)
        [IO.File]::Delete($headers)
    }
}

function Get-PinnedFile([string]$Uri, [string]$Target, [string]$Digest) {
    if (!(Test-Path -LiteralPath $Target -PathType Leaf)) {
        if ($VerifyOnly) { throw "Missing $Target" }
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($Target)) | Out-Null
        $temp = "$Target.partial"
        $complete = (Test-Path -LiteralPath $temp -PathType Leaf) -and (Get-FileHash -LiteralPath $temp).Hash -eq $Digest
        if (!$complete) {
            if ($Target -match '\.(dll|lib|zip)$') {
                Receive-SdkBinary $Uri $temp
            } else {
                & curl.exe --fail --location --silent --show-error --retry 4 --connect-timeout 30 --max-time 180 --output $temp $Uri
                if ($LASTEXITCODE) { throw "Download failed for $Uri" }
            }
            if ((Get-FileHash -LiteralPath $temp).Hash -ne $Digest) {
                throw "Wrong SHA-256 for $temp. Discard the partial file before retrying."
            }
        }
        [IO.File]::Move($temp, $Target)
    }
    Test-PinnedFile $Target $Digest
}
function Test-PinnedFile([string]$Target, [string]$Digest) {
    if (!(Test-Path -LiteralPath $Target -PathType Leaf)) { throw "Missing $Target" }
    if ((Get-FileHash -LiteralPath $Target).Hash -ne $Digest) { throw "Unexpected version at $Target" }
    if ($Target.EndsWith('.dll')) {
        $signature = Get-AuthenticodeSignature -LiteralPath $Target
        if ($signature.Status -ne 'Valid') { throw "Invalid signature at $Target ($($signature.Status))" }
        Write-Host "$Target $($signature.SignerCertificate.Subject) $Digest"
    }
}
function Get-PinnedSdkInput([string]$Vendor, [string]$Relative, [string]$Digest) {
    if ($Relative -notmatch '^[a-zA-Z0-9_./-]+$' -or $Relative.Contains('..')) { throw "Invalid SDK path $Relative" }
    $uri = "https://raw.githubusercontent.com/$($origins[$Vendor])/$Relative"
    Get-PinnedFile $uri "$Cache/$Vendor/$Relative" $Digest
}
function Get-ExtraInputs([string]$Vendor, [string]$Manifest, [string]$Prefix = '') {
    foreach ($line in Get-Content -LiteralPath "$root/$Manifest") {
        if ($line -notmatch '^([a-f0-9]{64})  (.+)$') { throw "Invalid $Manifest entry $line" }
        Get-PinnedSdkInput $Vendor "$Prefix$($Matches[2])" $Matches[1]
    }
}
function Get-StreamlineFiles {
    $target = "$Cache/streamline"
    $zip = $null
    try {
        foreach ($line in Get-Content -LiteralPath "$root/dlss/streamline/upstream.sha256") {
            if ($line -notmatch '^([a-f0-9]{64})  ([a-zA-Z0-9_./-]+)$' -or $Matches[2].Contains('..')) {
                throw "Invalid Streamline input $line"
            }
            $digest = $Matches[1]
            $name = $Matches[2]
            $file = "$target/$name"
            if (!$VerifyOnly -and !(Test-Path -LiteralPath $file)) {
                if (!$zip) {
                    $archive = "$target/streamline-sdk-v2.14.16.zip"
                    $url = 'https://github.com/NVIDIA-RTX/Streamline/releases/download/v2.14.16/streamline-sdk-v2.14.16.zip'
                    Get-PinnedFile $url $archive '32041e51db0cab709a271b72a352281b690c2abbd669a827809401a5dd23956b'
                    $zip = [IO.Compression.ZipFile]::OpenRead($archive)
                }
                $entry = $zip.GetEntry($name)
                if (!$entry) { throw "Missing Streamline ZIP entry $name" }
                [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($file)) | Out-Null
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $file)
            }
            Test-PinnedFile $file $digest
        }
    } finally {
        if ($zip) { $zip.Dispose() }
    }
    $env:CAELUM_STREAMLINE_SDK = $target
    $env:CAELUM_STREAMLINE_BRIDGE = "$root/dlss/build/native/windows-x86_64/caelum_dlss_sl.dll"
}

foreach ($vendor in $Providers) {
    foreach ($line in Get-Content -LiteralPath "$root/$vendor/upstream.sha256") {
        if ($line -notmatch '^([a-f0-9]{64})  (.+)$') { throw "Invalid $vendor SHA-256 entry $line" }
        $hash = $Matches[1]
        $file = $Matches[2]
        if ($file.StartsWith('vulkan/')) { continue }
        if (!$IncludeOptional -and $file.EndsWith('/nvngx_dlssd.dll')) { continue }
        if ($vendor -eq 'fsr') { $relative = "Kits/FidelityFX/$file" }
        elseif ($file.StartsWith("$vendor/")) { $relative = $file.Substring($vendor.Length + 1) }
        else { throw "Unknown $vendor SDK input $file" }
        Get-PinnedSdkInput $vendor $relative $hash
    }
    if ($IncludeOptional) {
        switch ($vendor) {
            'xess' { Get-ExtraInputs 'xess' 'xess/optional.sha256' }
            'fsr' {
                Get-ExtraInputs 'fsr' 'fsr/framegeneration.sha256' 'Kits/FidelityFX/'
                Get-ExtraInputs 'fsr' 'fsr/denoiser.sha256' 'Kits/FidelityFX/'
                Get-ExtraInputs 'antilag' 'fsr/antilag.sha256'
                $env:CAELUM_ANTILAG_SDK = "$Cache/antilag"
                $env:CAELUM_ANTILAG_BRIDGE = "$root/fsr/build/antilag/caelum_antilag2.dll"
            }
            'dlss' { Get-StreamlineFiles }
        }
    }
    [Environment]::SetEnvironmentVariable("CAELUM_$($vendor.ToUpperInvariant())_SDK", "$Cache\$vendor", 'Process')
}
foreach ($line in Get-Content -LiteralPath "$root/fsr/vulkan.sha256") {
    if ($line -notmatch '^([a-f0-9]{64})  (.+)$') { throw "Invalid Vulkan SHA-256 entry $line" }
    Get-PinnedSdkInput 'vulkan' "include/$($Matches[2])" $Matches[1]
}
$env:CAELUM_VULKAN_HEADERS = "$Cache\vulkan\include"
if (!$WithoutGlfw) {
    $archive = "$Cache/glfw.zip"
    $binary = "$Cache/glfw/lib-vc2022/glfw3.dll"
    if (!(Test-Path -LiteralPath $binary)) {
        Get-PinnedFile 'https://github.com/glfw/glfw/releases/download/3.4/glfw-3.4.bin.WIN64.zip' $archive '54efa829400f2a0537f742b2b3bdd74e437bb4f2f048e4b7d3c5557d11a611e6'
        if ($VerifyOnly) { throw "Missing $binary" }
        $zip = [IO.Compression.ZipFile]::OpenRead($archive)
        try {
            foreach ($file in 'lib-vc2022/glfw3.dll','LICENSE.md') {
                $target = "$Cache/glfw/$file"
                [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target)) | Out-Null
                $entry = $zip.GetEntry("glfw-3.4.bin.WIN64/$file")
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target)
            }
        } finally { $zip.Dispose() }
    }
    if ((Get-FileHash -LiteralPath $binary).Hash -ne '4429adff46d4d1038bb5836cecc59661eef7126e4941de6fdfde8855e7c14bb1') {
        throw "Unexpected GLFW runtime at $binary"
    }
    $env:CAELUM_GLFW_DLL = $binary
}
if (!$env:CAELUM_DXC -and $env:VULKAN_SDK) { $env:CAELUM_DXC = "$env:VULKAN_SDK\Bin\dxc.exe" }
if ($Providers -contains 'dlss') { $env:CAELUM_DLSS_BRIDGE = "$root\dlss\build\native\windows-x86_64\caelum_dlss_ngx.dll" }
Write-Host "Validated SDK inputs at $Cache. Environment variables apply to this PowerShell process."
