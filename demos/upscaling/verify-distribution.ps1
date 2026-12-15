# SPDX-License-Identifier: Apache-2.0
# Check a local repository, never a remote publishing destination.
[CmdletBinding()]
param(
    [string]$Repository,
    [switch]$Offline,
    [switch]$InspectOnly,
    [switch]$IncludeOptional,
    [string]$Version = '1.0-SNAPSHOT'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$buildArgs = @('--no-configuration-cache', '--max-workers=4', '--console=plain')
if ($Offline) { $buildArgs += '--offline' }
function Invoke-CaelumGradle([string[]]$Tasks) {
    & "$root/gradlew.bat" @Tasks @buildArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with $LASTEXITCODE for $Tasks" }
}
function Get-Candidate([string]$Module, [string]$Pattern) {
    $files = @(Get-ChildItem -LiteralPath "$directory/caelum-$Module/$Version" -File |
        Where-Object { $_.Name -match $Pattern })
    if ($files.Count -ne 1) { throw "Expected one $Module artifact matching $Pattern, found $($files.Count)" }
    return $files[0]
}
function Test-Archive([IO.FileInfo]$File, [string[]]$Required) {
    $zip = [IO.Compression.ZipFile]::OpenRead($File.FullName)
    try {
        $names = $zip.Entries.FullName
        foreach ($entry in $Required) {
            if (!($names -match $entry)) { throw "$File is missing $entry" }
        }
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName -match '\.(dll|lib|so|dylib|pdb|exe|obj|spv|dxil)$|/upscaling/|/demo/|/test/.*\.class$') {
                throw "Unexpected payload in $File $($entry.FullName)"
            }
            if ($entry.Length -eq 0) { continue }
            $reader = [IO.StreamReader]::new($entry.Open())
            try {
                if ($reader.ReadToEnd() -match '(?i)[a-z]:[\\/]+Users[\\/]+|/home/[^/]+/\.gradle/') {
                    throw "Local path in $File $($entry.FullName)"
                }
            } finally { $reader.Dispose() }
        }
        Write-Output "$($File.Name) $($names.Count) entries $((Get-FileHash $File.FullName).Hash)"
    } finally { $zip.Dispose() }
}
function Test-Dependencies([string[]]$Expected, [string[]]$Actual, [string]$Label) {
    if (Compare-Object ($Expected | Sort-Object) ($Actual | Sort-Object)) {
        throw "Unexpected dependencies for $Label [$Actual], expected [$Expected]"
    }
}

Push-Location $root
try {
    $vendors = @('xess', 'fsr', 'dlss')
    if (!$Repository) {
        if ($InspectOnly) { throw 'Provide -Repository when using -InspectOnly' }
        $Repository = "$PSScriptRoot/build/candidate-$([Guid]::NewGuid().ToString('N'))"
        $uri = ([Uri]([IO.Path]::GetFullPath($Repository))).AbsoluteUri
        $tasks = @('core', 'dxgi', 'directx', 'vulkan', 'bom') + $vendors | ForEach-Object {
            ":caelum-$_" + ':publishAllPublicationsToCaelumRepository'
        }
        Invoke-CaelumGradle ($tasks + @("-PmavenRepositoryUrl=$uri", "-PcaelumVersion=$Version"))
    }
    $Repository = (Resolve-Path -LiteralPath $Repository).Path
    $directory = "$Repository/net/echonolix"
    $bom = [xml](Get-Content (Get-Candidate 'bom' '\.pom$').FullName -Raw)
    $platform = Get-Content (Get-Candidate 'bom' '\.module$').FullName -Raw | ConvertFrom-Json
    foreach ($vendor in $vendors) {
        $module = "caelum-$vendor"
        $decl = @($bom.project.dependencyManagement.dependencies.dependency |
            Where-Object { $_.artifactId -eq $module -and $_.version -eq $Version })
        if ($decl.Count -ne 1) { throw "BOM POM missing $module" }
        foreach ($variant in $platform.variants) {
            if (!($variant.dependencyConstraints | Where-Object { $_.module -eq $module -and $_.version.requires -eq $Version })) {
                throw "BOM metadata missing $module in $($variant.name)"
            }
        }
        $pom = [xml](Get-Content (Get-Candidate $vendor '\.pom$').FullName -Raw)
        $deps = $pom.project.dependencies.dependency
        $api = @('caelum-core','caelum-vulkan','caelum-dxgi','kotlin-stdlib')
        $extra = @('annotations')
        if ($vendor -ne 'dlss') { $extra += 'caelum-directx' }
        Test-Dependencies $api @($deps | Where-Object scope -eq 'compile' | ForEach-Object artifactId) "$module POM compile"
        Test-Dependencies $extra @($deps | Where-Object scope -eq 'runtime' | ForEach-Object artifactId) "$module POM runtime"
        $metadata = Get-Content (Get-Candidate $vendor '\.module$').FullName -Raw | ConvertFrom-Json
        $compile = $metadata.variants | Where-Object name -eq 'apiElements'
        $runtime = $metadata.variants | Where-Object name -eq 'runtimeElements'
        Test-Dependencies $api $compile.dependencies.module "$module apiElements"
        Test-Dependencies ($api + $extra) $runtime.dependencies.module "$module runtimeElements"
        foreach ($variant in $metadata.variants) {
            foreach ($file in $variant.files) {
                $artifact = Get-Candidate $vendor $(if ($variant.name -eq 'sourcesElements') { '-sources\.jar$' } else { '(?<!-sources)\.jar$' })
                if ($file.sha256 -ne (Get-FileHash $artifact.FullName).Hash) { throw "Metadata hash mismatch for $artifact" }
            }
        }
        $common = @('^LICENSE$', 'UPSTREAM\.md$', 'SURFACE\.md$', 'upstream\.sha256$',
            @{xess='INTEL-LICENSE.txt$'; fsr='LICENSE-AMD.txt$'; dlss='NOTICE.md$'}[$vendor])
        $main = Get-Candidate $vendor '(?<!-sources)\.jar$'
        $source = Get-Candidate $vendor '-sources\.jar$'
        $classes = @("/$vendor/$($vendor)Runtime\.class$", "/$vendor/structs/.+\.class$")
        $sources = @("/$vendor/$($vendor)Runtime\.kt$", "/$vendor/structs/.+\.kt$", '^include/.+\.h$')
        switch ($vendor) {
            'xess' {
                $common += 'optional\.sha256$'
                $classes += @('/xess/XellRuntime\.class$', '/xess/XefgRuntime\.class$')
                $sources += @('/xess/Xell\.kt$', '/xess/Xefg\.kt$', '/xess/XefgD3D12Context\.kt$')
            }
            'fsr' {
                $common += @('framegeneration\.sha256$', 'denoiser\.sha256$', 'antilag\.sha256$',
                    'vulkan\.sha256$', 'LICENSE-ANTILAG2\.txt$', 'LICENSE-VULKAN\.txt$')
                $classes += @('/fsr/FsrFrameGeneration\.class$', '/fsr/FsrAntiLagD3D12\.class$',
                    '/fsr/FsrAntiLagVulkan\.class$', '/fsr/FsrDenoiser\.class$')
                $sources += @('^src/main/cpp/caelum_antilag2\.cpp$', '^include/framegeneration\.h$',
                    '^include/denoiser\.h$', '^tools/build_antilag\.py$')
            }
            'dlss' {
                $common += 'streamline/upstream\.sha256$'
                $classes += @('/dlss/streamline/StreamlineRuntime\.class$', '/dlss/DlssdVulkanFeature\.class$',
                    '/dlss/DlssdD3D12Feature\.class$', '^META-INF/caelum/dlss/upstream\.sha256$')
                $sources += @('^upstream\.sha256$', '^src/main/cpp/caelum_dlss_ngx\.cpp$',
                    '^streamline/include/caelum_dlss_sl\.h$', '^streamline/src/caelum_dlss_sl\.cpp$',
                    '^streamline/src/sl_conversions\.hpp$', '^streamline/build-sl\.ps1$')
            }
        }
        Test-Archive $main ($common + $classes)
        Test-Archive $source ($common + $sources)
    }

    if (!$InspectOnly) {
        if (!$env:CAELUM_DLSS_BRIDGE) {
            $env:CAELUM_DLSS_BRIDGE = "$root/dlss/build/native/windows-x86_64/caelum_dlss_ngx.dll"
        }
        if ($IncludeOptional -and !$env:CAELUM_STREAMLINE_BRIDGE) {
            $env:CAELUM_STREAMLINE_BRIDGE = "$root/dlss/build/native/windows-x86_64/caelum_dlss_sl.dll"
        }
        $optional = $IncludeOptional.IsPresent.ToString().ToLowerInvariant()
        foreach ($vendor in $vendors) {
            foreach ($classpath in @($vendor, 'all')) {
                Invoke-CaelumGradle @('-p', "$PSScriptRoot/consumer", 'verifyConsumer', "-Prepository=$Repository",
                    "-Pcandidate=$Version", "-Pvendor=$classpath", "-Pselected=$vendor", "-PoptionalSdk=$optional")
            }
        }
    }
    "Local candidate verified $Repository"
} finally { Pop-Location }
