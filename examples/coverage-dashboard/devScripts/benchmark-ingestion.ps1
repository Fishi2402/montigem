<#
.SYNOPSIS
    Benchmarks coverage bundle packaging, archive footprint, and upload/ingestion latency.

.DESCRIPTION
    Optionally prepares upstream coverage artifacts once (`-Pcoverage`), then runs paired
    pack -> upload iterations (`Warmups + Runs`). Each iteration generates a fresh unique
    40-character hex commit hash passed via `-Pcoverage.commitHash=<hash>` so repeated
    uploads never collide with the duplicate-commit guard. Packaging and upload/ingestion
    durations are timed and reported separately.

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
    Number of warm-up pack + upload iterations discarded before measurement (default: 1).

.PARAMETER Runs
    Number of measured pack + upload iterations (default: 5).

.PARAMETER SkipPrepare
    Skip the initial untimed `-Pcoverage` preparation step (assumes coverage reports and
    source maps already exist on disk).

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

    [switch]$SkipPrepare,

    [string]$CsvPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression.FileSystem

$inv = [System.Globalization.CultureInfo]::InvariantCulture
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()

function Format-Inv {
    param([double]$Value, [string]$Format = "0.000")
    return [string]::Format($inv, "{0:$Format}", $Value)
}

function New-CommitHash {
    $bytes = New-Object byte[] 20
    $rng.GetBytes($bytes)
    return ([System.BitConverter]::ToString($bytes)).Replace("-", "").ToLowerInvariant()
}

function Get-Stats {
    param([System.Collections.Generic.List[double]]$Samples)

    $count = $Samples.Count
    $sorted = $Samples | Sort-Object
    $mean = ($Samples | Measure-Object -Average).Average
    $median = if ($count % 2 -eq 0) {
        ($sorted[($count / 2) - 1] + $sorted[$count / 2]) / 2.0
    } else {
        $sorted[[math]::Floor($count / 2)]
    }

    $stdDev = 0.0
    if ($count -gt 1) {
        $sumSq = ($Samples | ForEach-Object { [math]::Pow($_ - $mean, 2) } | Measure-Object -Sum).Sum
        $stdDev = [math]::Sqrt($sumSq / ($count - 1))
    }

    return [PSCustomObject]@{
        Mean   = $mean
        Median = $median
        StdDev = $stdDev
    }
}

$isWinHost = ($env:OS -eq "Windows_NT") -or [bool](Get-Variable -Name IsWindows -ValueOnly -ErrorAction SilentlyContinue)
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..")).Path
$gradleWrapper = Join-Path $repoRoot $(if ($isWinHost) { "gradlew.bat" } else { "gradlew" })
if (-not (Test-Path $gradleWrapper)) {
    throw "Gradle wrapper '$gradleWrapper' not found (resolved repo root: '$repoRoot')."
}

function Invoke-Gradle {
    param(
        [string[]]$GradleArgs,
        [string]$ContextLabel
    )

    $stdoutLog = [System.IO.Path]::GetTempFileName()
    $stderrLog = [System.IO.Path]::GetTempFileName()
    try {
        $fullArgs = @("-p", $repoRoot) + @($GradleArgs) + @("--console=plain")
        if ($isWinHost) {
            $quotedArgs = ($fullArgs | ForEach-Object {
                if ($_ -match '[\s"=]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
            }) -join ' '
            $filePath = "cmd.exe"
            $argList = @("/d", "/c", "`"`"$gradleWrapper`" $quotedArgs`"")
        } else {
            $filePath = $gradleWrapper
            $argList = $fullArgs
        }

        $proc = Start-Process -FilePath $filePath `
            -ArgumentList $argList `
            -WorkingDirectory $repoRoot `
            -NoNewWindow `
            -PassThru `
            -RedirectStandardOutput $stdoutLog `
            -RedirectStandardError $stderrLog
        $null = $proc.Handle
        $proc.WaitForExit()

        if ($proc.ExitCode -ne 0) {
            $errTail = (Get-Content -Path $stderrLog -Tail 30 -ErrorAction SilentlyContinue) -join "`n"
            $outTail = (Get-Content -Path $stdoutLog -Tail 30 -ErrorAction SilentlyContinue) -join "`n"
            throw "Gradle exited with code $($proc.ExitCode) during $ContextLabel.`n--- STDERR ---`n$errTail`n--- STDOUT ---`n$outTail"
        }
    } finally {
        Remove-Item -Path $stdoutLog, $stderrLog -Force -ErrorAction SilentlyContinue
    }
}

# Resolve ZipPath relative to repo root if not already absolute
$resolvedZipPath = if ([System.IO.Path]::IsPathRooted($ZipPath)) { $ZipPath } else { Join-Path $repoRoot $ZipPath }

try {
    # 0. Ensure coverage artifacts & .map files are present and up-to-date (untimed)
    if (-not $SkipPrepare) {
        Write-Host "`n[Prepare] Ensuring coverage artifacts exist: $gradleWrapper -p $repoRoot $PackageTask -Pcoverage" -ForegroundColor Cyan
        Invoke-Gradle -GradleArgs @($PackageTask, "-Pcoverage") -ContextLabel "coverage preparation"
    }

    $uploadArgs = @($UploadTask, "--rerun", "-x", $PackageTask)
    if ($UploadUrl) {
        $uploadArgs += "-Pcoverage.uploadUrl=$UploadUrl"
    }

    # 1. Warm-up iterations (paired pack -> upload, each with a fresh commit hash)
    if ($Warmups -gt 0) {
        Write-Host "`n[Warm-up] Running $Warmups paired pack -> upload iteration(s)..." -ForegroundColor Cyan
        for ($i = 1; $i -le $Warmups; $i++) {
            $commitHash = New-CommitHash
            $shortHash = $commitHash.Substring(0, 8)
            Write-Host ("  Warm-up {0,2}/{1} [{2}]: packing & uploading..." -f $i, $Warmups, $shortHash) -ForegroundColor DarkGray

            Invoke-Gradle -GradleArgs @($PackageTask, "--rerun", "-Pcoverage.commitHash=$commitHash") -ContextLabel "warm-up $i ($PackageTask)"
            Invoke-Gradle -GradleArgs $uploadArgs -ContextLabel "warm-up $i ($UploadTask)"
        }
    }

    # 2. Measured iterations (paired pack -> upload, each with a fresh commit hash)
    Write-Host "`n[Benchmark] Running $Runs measured paired pack -> upload iteration(s)..." -ForegroundColor Cyan
    $packageSamples = New-Object System.Collections.Generic.List[double]
    $uploadSamples  = New-Object System.Collections.Generic.List[double]

    $entryCount        = $null
    $compressedMB      = $null
    $uncompressedMB    = $null
    $compressionRatio  = $null

    for ($i = 1; $i -le $Runs; $i++) {
        $commitHash = New-CommitHash
        $shortHash = $commitHash.Substring(0, 8)

        $swPack = [System.Diagnostics.Stopwatch]::StartNew()
        Invoke-Gradle -GradleArgs @($PackageTask, "--rerun", "-Pcoverage.commitHash=$commitHash") -ContextLabel "run $i ($PackageTask)"
        $swPack.Stop()

        if ($null -eq $entryCount) {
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

            Write-Host ("  [Archive] {0}: {1} entries, {2} MB compressed, {3} MB uncompressed ({4}x)" -f `
                $zipFile.Name, $entryCount, (Format-Inv $compressedMB "0.00"), (Format-Inv $uncompressedMB "0.00"), (Format-Inv $compressionRatio "0.00")) -ForegroundColor DarkGray
        }

        $swUpload = [System.Diagnostics.Stopwatch]::StartNew()
        Invoke-Gradle -GradleArgs $uploadArgs -ContextLabel "run $i ($UploadTask)"
        $swUpload.Stop()

        $packSec   = $swPack.Elapsed.TotalSeconds
        $uploadSec = $swUpload.Elapsed.TotalSeconds
        $packageSamples.Add($packSec)
        $uploadSamples.Add($uploadSec)

        Write-Host ("  Run     {0,2}/{1} [{2}]: package = {3,7} s | upload = {4,7} s" -f `
            $i, $Runs, $shortHash, (Format-Inv $packSec), (Format-Inv $uploadSec))
    }

    # 3. Compute separate summary statistics for packing and uploading
    $packStats   = Get-Stats -Samples $packageSamples
    $uploadStats = Get-Stats -Samples $uploadSamples

    $summary = [PSCustomObject]@{
        Runs             = $Runs
        ZipEntries       = $entryCount
        Compressed_MB    = Format-Inv $compressedMB "0.00"
        Uncompressed_MB  = Format-Inv $uncompressedMB "0.00"
        CompressionRatio = "$(Format-Inv $compressionRatio '0.00')x"
        PackageMean_s    = Format-Inv $packStats.Mean
        PackageMedian_s  = Format-Inv $packStats.Median
        PackageStdDev_s  = Format-Inv $packStats.StdDev
        UploadMean_s     = Format-Inv $uploadStats.Mean
        UploadMedian_s   = Format-Inv $uploadStats.Median
        UploadStdDev_s   = Format-Inv $uploadStats.StdDev
    }

    Write-Host "`n==================== Benchmark Summary ====================" -ForegroundColor Green
    $summary | Format-List

    if ($CsvPath) {
        $summary | Export-Csv -Path $CsvPath -NoTypeInformation -Encoding UTF8
        Write-Host "Saved results to $CsvPath" -ForegroundColor Green
    }
} finally {
    $rng.Dispose()
}
