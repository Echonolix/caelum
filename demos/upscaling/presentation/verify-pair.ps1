[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Control,
    [Parameter(Mandatory)][string]$Generated,
    [ValidateRange(1, 5)][int]$MinimumIntermediatePositions = 1,
    [string]$Tool = (Join-Path $PSScriptRoot 'build\window-trace.exe')
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$invariant = [System.Globalization.CultureInfo]::InvariantCulture

function Read-WindowTrace {
    param([string]$Directory, [string]$Mode, [string]$WrongMode)
    $root = (Resolve-Path -LiteralPath $Directory).Path
    $negative = & $Tool --verify $root $WrongMode
    if ($LASTEXITCODE -ne 3 -or ($negative | ConvertFrom-Json).pass) {
        throw "Opposite-mode verification did not reject $root"
    }
    $json = & $Tool --verify $root $Mode
    if ($LASTEXITCODE -ne 0) { throw "Offline $Mode verification failed for $root ($json)" }
    $verdict = $json | ConvertFrom-Json

    $rows = @(Import-Csv -LiteralPath (Join-Path $root 'samples.csv'))
    $binary = Join-Path $root 'pixels.bin'
    $stream = [System.IO.BinaryReader]::new([System.IO.File]::OpenRead($binary))
    try {
        $header = [System.Text.Encoding]::ASCII.GetString($stream.ReadBytes(8))
        if ($header -cne "CAEWGC1`0") { throw "Unsupported trace format in $binary" }
        $width = $stream.ReadInt32()
        $height = $stream.ReadInt32()
        $first = $stream.ReadInt32()
        $submissions = $stream.ReadInt32()
        $samples = $stream.ReadInt32()
        if ($rows.Length -ne $samples) { throw "Sample count does not match $binary" }
        $stream.BaseStream.Position += 12 * $submissions
        $hudWidth = [Math]::Floor($width * 285 / 1000) - [Math]::Floor($width * 75 / 1000)
        $hudHeight = [Math]::Floor($height * 150 / 1000) - [Math]::Floor($height * 75 / 1000)
        $skip = 4 * (9 * $width + $hudWidth * $hudHeight + 5)
        for ($i = 0; $i -lt $samples; ++$i) {
            $timestamp = $stream.ReadInt64()
            if ([int]$rows[$i].index -ne $i -or [long]$rows[$i].systemRelativeTime100ns -ne $timestamp) {
                throw "CSV order or timestamp mismatch at sample $i in $root"
            }
            $stream.BaseStream.Position += $skip
        }
    } finally {
        $stream.Dispose()
    }

    $intervals = [ordered]@{}
    for ($i = $first; $i -lt 144; ++$i) { $intervals[[string]$i] = 0 }
    $count = 0
    $apps = 0
    $anchor = -1
    $pending = 0
    foreach ($row in $rows) {
        if ($row.class -notin 'application', 'intermediate') { continue }
        $position = [double]::Parse($row.projectedId, $invariant)
        if ($row.class -eq 'application') {
            $next = [int][Math]::Round($position)
            if ($next -le $anchor -or $next -lt $first -or $next -gt 144 -or
                [math]::Abs($next - $position) -gt 0.150001) { throw "Invalid anchor in $root" }
            if ($pending -gt 0) {
                if ($next -ne $anchor + 1) { throw "Intermediate sample lacks the second endpoint in $root" }
                $intervals[[string]$anchor] = $pending
                $pending = 0
            }
            $anchor = $next
            $apps++
        } else {
            $phase = $position - $anchor
            if ($phase -lt 0.219999 -or $phase -gt 0.780001) { throw "Invalid intermediate position in $root" }
            $pending++
            $count++
        }
    }
    $occupied = @($intervals.Values | Where-Object { $_ -gt 0 }).Length
    if ($pending -or $apps -ne $verdict.observedApps -or $count -ne $verdict.intermediatePositions -or
        $occupied -ne $verdict.bracketedIntervals -or $verdict.appSubmissions -ne $intervals.Count + 1) {
        throw "CSV measurements disagree with the native pixel replay in $root"
    }
    $histogram = [ordered]@{}
    foreach ($group in ($intervals.Values | Group-Object | Sort-Object Name)) {
        $histogram[$group.Name] = $group.Count
    }
    [pscustomobject]@{
        mode = $Mode
        pixelSha256 = (Get-FileHash -LiteralPath $binary -Algorithm SHA256).Hash
        size = "${width}x${height}"
        first = $first
        appSubmissions = $verdict.appSubmissions
        observedApps = $apps
        intermediatePositions = $count
        intervalsByIntermediateCount = $histogram
        completeIntervals = $verdict.completeIntervals
        qualifyingIntervals = $verdict.completeIntervals.PSObject.Properties["$($MinimumIntermediatePositions + 1)x"].Value
        oppositeModeRejected = $true
    }
}

$ordinary = Read-WindowTrace $Control off on
$active = Read-WindowTrace $Generated on off
if ($ordinary.size -ne $active.size -or $ordinary.first -ne $active.first) {
    throw 'The two traces have different client dimensions or motion intervals'
}
if ($active.qualifyingIntervals -lt 4) {
    throw "Only $($active.qualifyingIntervals) intervals had at least $MinimumIntermediatePositions evenly spaced intermediate positions"
}
[pscustomobject]@{
    control = $ordinary
    generated = $active
    minimumIntermediatePositions = $MinimumIntermediatePositions
} | ConvertTo-Json -Depth 5
