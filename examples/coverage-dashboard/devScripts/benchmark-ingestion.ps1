<#
.SYNOPSIS
    Benchmarks coverage bundle packaging, archive footprint, and upload/ingestion latency.

.DESCRIPTION
    Executes `:examples:coverage-dashboard:packageCoverageBundle --rerun`, inspects the
    resulting ZIP archive to measure compressed and uncompressed footprints (matching
    server-side extraction), and benchmarks `:examples:coverage-dashboard:uploadCoverageBundle --rerun`
    (with `-x packageCoverageBundle` to exclude packaging/input-hashing overhead).

.PARAMETER PackageTask
    Gradle task that builds the coverage bundle
    (default: :examples:coverage-dashboard:packageCoverageBundle).

.PARAMETER UploadTask
    Gradle task that uploads the coverage bundle
    (default: :examples:coverage-dashboard:uploadCoverageBundle).

.PARAMETER ZipPath
    Path to the generated coverage bundle ZIP
    (default: examples\coverage-dashboard\build\coverage-bundle\coverage-bundle.zip).

.PARAMETER UploadUrl
    Optional override for -Pcoverage.uploadUrl (task defaults to http://localhost:8081/umlp/api/v1/runs).

.PARAMETER Warmups
    Number of warm-up upload runs discarded before measurement (default: 1).

.PARAMETER Runs
    Number of measured upload runs (default: 5).

.PARAMETER SkipPackage
    Skip running the packaging task and benchmark an existing ZIP archive at -ZipPath.

.PARAMETER CsvPath
    Optional file path to export the summary metrics as CSV (invariant culture).
#>

[CmdletBinding()]
param(
    [ValidateNotNullOrEmpty()]
    [string]$PackageTask = ":examples:coverage-dashboard:packageCoverageBundle",

    [ValidateNotNullOrEmpty()]
    [string]$UploadTask = ":examples:coverage-dashboard:uploadCoverageBundle",

    [ValidateNotNullOrEmpty()]
    [string]$ZipPath = "examples\coverage-dashboard\build\coverage-bundle\coverage-bundle.zip",

    [string]$UploadUrl,

    [ValidateRange(0, 20)]
    [int]$Warmups = 1,

    [ValidateRange(1, 100)]
    [int]$Runs = 5,

    [switch]$SkipPackage,

    [string]$CsvPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression.FileSystem

$inv = [System.Globalization.CultureInfo]::InvariantCulture

function Format-Inv {
    param([double]$Value, [string]$Format = "0.000")
    return [string]::Format($inv, "{0:$Format}", $Value)
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..")).Path
$gradleWrapper = Join-Path $repoRoot $(if ($IsWindows -or $env:OS -eq "Windows_NT") { "gradlew.bat" } else { "gradlew" })
if (-not (Test-Path $gradleWrapper)) {
    throw "Gradle wrapper '$gradleWrapper' not found (resolved repo root: '$repoRoot')."
}

# Resolve ZipPath relative to repo root if not already absolute
$resolvedZipPath = if ([System.IO.Path]::IsPathRooted($ZipPath)) { $ZipPath } else { Join-Path $repoRoot $ZipPath }

# 0. Ensure coverage artifacts & .map files are present and up-to-date (untimed)
if (-not $SkipPackage) {
    Write-Host "`n[Prepare] Ensuring coverage artifacts exist: $gradleWrapper -p $repoRoot $PackageTask -Pcoverage" -ForegroundColor Cyan
    & $gradleWrapper -p $repoRoot $PackageTask "-Pcoverage" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle exited with code $LASTEXITCODE during coverage preparation."
    }
}

# 1. Package coverage bundle (optional)
$packageTimeSec = $null
if (-not $SkipPackage) {
    Write-Host "`n[Package] Running: $gradleWrapper $PackageTask --rerun" -ForegroundColor Cyan
    $swPack = [System.Diagnostics.Stopwatch]::StartNew()
    & $gradleWrapper -p $repoRoot $PackageTask "-Pcoverage --rerun" | Out-Null
    $swPack.Stop()

    if ($LASTEXITCODE -ne 0) {
        throw "Gradle exited with code $LASTEXITCODE during '$PackageTask'."
    }

    $packageTimeSec = $swPack.Elapsed.TotalSeconds
    Write-Host ("  Completed in {0} s" -f (Format-Inv $packageTimeSec)) -ForegroundColor DarkGray
}

# 2. Inspect compressed & uncompressed archive footprint
if (-not (Test-Path $resolvedZipPath)) {
    throw "Coverage bundle not found at '$resolvedZipPath'."
}
$zipFile = Get-Item $resolvedZipPath
$compressedBytes = $zipFile.Length

$archive = [System.IO.Compression.ZipFile]::OpenRead($zipFile.FullName)
try {
    $entryCount        = $archive.Entries.Count
    $uncompressedBytes = ($archive.Entries | Measure-Object -Property Length -Sum).Sum
} finally {
    $archive.Dispose()
}

$compressedMB     = $compressedBytes / 1MB
$uncompressedMB   = $uncompressedBytes / 1MB
$compressionRatio = if ($compressedBytes -gt 0) { $uncompressedBytes / $compressedBytes } else { 0.0 }

Write-Host "`n[Archive] $($zipFile.Name)" -ForegroundColor Cyan
Write-Host ("  Entries:      {0}" -f $entryCount)
Write-Host ("  Compressed:   {0} MB" -f (Format-Inv $compressedMB "0.00"))
Write-Host ("  Uncompressed: {0} MB ({1}x ratio)" -f (Format-Inv $uncompressedMB "0.00"), (Format-Inv $compressionRatio "0.00"))

# 3. Benchmark upload + synchronous REST ingestion via Gradle task
$uploadArgs = @($UploadTask, "--rerun", "-x", $PackageTask)
if ($UploadUrl) {
    $uploadArgs += "-Pcoverage.uploadUrl=$UploadUrl"
}

Write-Host "`n[Upload & Ingest] Running: $gradleWrapper $($uploadArgs -join ' ') ($Warmups warm-up + $Runs measured runs)" -ForegroundColor Cyan

for ($i = 1; $i -le $Warmups; $i++) {
    Write-Host ("  Warm-up {0,2}/{1}..." -f $i, $Warmups) -ForegroundColor DarkGray
    & $gradleWrapper @uploadArgs | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle exited with code $LASTEXITCODE during warm-up $i ($UploadTask)."
    }
}

$samples = New-Object System.Collections.Generic.List[double]
for ($i = 1; $i -le $Runs; $i++) {
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    & $gradleWrapper -p $repoRoot @uploadArgs | Out-Null
    $sw.Stop()

    if ($LASTEXITCODE -ne 0) {
        throw "Gradle exited with code $LASTEXITCODE during run $i ($UploadTask)."
    }

    $elapsed = $sw.Elapsed.TotalSeconds
    $samples.Add($elapsed)
    Write-Host ("  Run     {0,2}/{1}: {2,7} s" -f $i, $Runs, (Format-Inv $elapsed))
}

# 4. Compute summary statistics (sample standard deviation if Runs > 1)
$sorted = $samples | Sort-Object
$mean   = ($samples | Measure-Object -Average).Average
$median = if ($Runs % 2 -eq 0) {
    ($sorted[($Runs / 2) - 1] + $sorted[$Runs / 2]) / 2.0
} else {
    $sorted[[math]::Floor($Runs / 2)]
}

$stdDev = 0.0
if ($Runs -gt 1) {
    $sumSq  = ($samples | ForEach-Object { [math]::Pow($_ - $mean, 2) } | Measure-Object -Sum).Sum
    $stdDev = [math]::Sqrt($sumSq / ($Runs - 1))
}

$summary = [PSCustomObject]@{
    PackageTime_s    = if ($null -ne $packageTimeSec) { Format-Inv $packageTimeSec } else { "-" }
    ZipEntries       = $entryCount
    Compressed_MB    = Format-Inv $compressedMB "0.00"
    Uncompressed_MB  = Format-Inv $uncompressedMB "0.00"
    CompressionRatio = "$(Format-Inv $compressionRatio '0.00')x"
    IngestRuns       = $Runs
    IngestMean_s     = Format-Inv $mean
    IngestMedian_s   = Format-Inv $median
    IngestStdDev_s   = Format-Inv $stdDev
}

Write-Host "`n==================== Ingestion Summary ====================" -ForegroundColor Green
$summary | Format-List

if ($CsvPath) {
    $summary | Export-Csv -Path $CsvPath -Encoding UTF8
    Write-Host "Saved results to $CsvPath" -ForegroundColor Green
}