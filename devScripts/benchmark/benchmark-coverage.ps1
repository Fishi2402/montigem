# (c) https://github.com/MontiCore/monticore

<#
.SYNOPSIS
    Benchmarks Gradle task runtime overhead with and without -Pcoverage enabled.

.DESCRIPTION
    Executes one or more Gradle tasks using `--rerun` (leaving upstream tasks UP-TO-DATE)
    across configurable warm-up and measured iterations. By default, runs both the
    uninstrumented baseline and the `-Pcoverage` instrumented configuration to report
    Mean, Median, Standard Deviation, and Slowdown factor.

.PARAMETER Tasks
    One or more Gradle task names to benchmark (default: umlpJava2ts, guiJava2ts).

.PARAMETER Warmups
    Number of warm-up iterations discarded before measurement (default: 2).

.PARAMETER Runs
    Number of measured iterations per configuration (default: 10).

.PARAMETER Mode
    Which configuration(s) to run: Both, Baseline, or Coverage (default: Both).

.PARAMETER CoverageArgs
    One or more extra Gradle arguments passed in Coverage mode (default: -Pcoverage).

.PARAMETER CsvPath
    Optional file path to export the summary results as CSV.

.EXAMPLE
    .\devScripts\benchmark\benchmark-coverage.ps1
    Benchmarks both umlpJava2ts and guiJava2ts (baseline vs. -Pcoverage).

.EXAMPLE
    .\devScripts\benchmark\benchmark-coverage.ps1 -Tasks ":examples:jsweet-test:backend:umlp2java" -CoverageArgs "-Pumlp.templateSourceMapping=include_sources" -CsvPath results.csv
    Benchmarks umlp2java without vs. with templateSourceMapping=include_sources and writes results.csv.
#>

[CmdletBinding()]
param(
    [ValidateNotNullOrEmpty()]
    [string[]]$Tasks = @(":examples:jsweet-test:frontend:umlpJava2ts", ":examples:jsweet-test:frontend:guiJava2ts"),

    [ValidateRange(0, 20)]
    [int]$Warmups = 2,

    [ValidateRange(1, 100)]
    [int]$Runs = 10,

    [ValidateSet("Both", "Baseline", "Coverage")]
    [string]$Mode = "Both",

    [ValidateNotNullOrEmpty()]
    [string[]]$CoverageArgs = @("-Pcoverage"),

    [string]$CsvPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

# Resolve Gradle wrapper cross-platform (Windows PowerShell & pwsh on Linux/macOS)
$gradleWrapper = if ($IsWindows -or $env:OS -eq "Windows_NT") { ".\gradlew.bat" } else { "./gradlew" }
if (-not (Test-Path $gradleWrapper)) {
    throw "Gradle wrapper '$gradleWrapper' not found. Run this script from the repository root."
}

function Invoke-TaskBenchmark {
    param(
        [string]$TaskName,
        [bool]$WithCoverage
    )

    $label = if ($WithCoverage) { "Coverage" } else { "Baseline" }
    $argsList = @($TaskName, "--rerun")
    if ($WithCoverage) { $argsList += $CoverageArgs }

    Write-Host "`n[$TaskName | $label] Running: $gradleWrapper $($argsList -join ' ')" -ForegroundColor Cyan

    # Warm-up iterations
    for ($i = 1; $i -le $Warmups; $i++) {
        Write-Host ("  Warm-up {0,2}/{1}..." -f $i, $Warmups) -ForegroundColor DarkGray
        & $gradleWrapper @argsList | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle exited with code $LASTEXITCODE during warm-up $i ($TaskName, $label)."
        }
    }

    # Measured iterations
    $samples = New-Object System.Collections.Generic.List[double]
    for ($i = 1; $i -le $Runs; $i++) {
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        & $gradleWrapper @argsList | Out-Null
        $sw.Stop()

        if ($LASTEXITCODE -ne 0) {
            throw "Gradle exited with code $LASTEXITCODE during run $i ($TaskName, $label)."
        }

        $elapsed = $sw.Elapsed.TotalSeconds
        $samples.Add($elapsed)
        Write-Host ("  Run     {0,2}/{1}: {2,7:N3} s" -f $i, $Runs, $elapsed)
    }

    # Compute summary statistics (sample standard deviation if Runs > 1)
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

    return [PSCustomObject]@{
        Task       = $TaskName
        Mode       = $label
        Runs       = $Runs
        Mean_s     = [math]::Round($mean, 3)
        Median_s   = [math]::Round($median, 3)
        StdDev_s   = [math]::Round($stdDev, 3)
        Slowdown_x = "-"
    }
}

$results = New-Object System.Collections.Generic.List[object]

foreach ($task in $Tasks) {
    $baseResult = $null
    $covResult  = $null

    if ($Mode -in @("Both", "Baseline")) {
        $baseResult = Invoke-TaskBenchmark -TaskName $task -WithCoverage $false
        $results.Add($baseResult)
    }

    if ($Mode -in @("Both", "Coverage")) {
        $covResult = Invoke-TaskBenchmark -TaskName $task -WithCoverage $true
        if ($null -ne $baseResult -and $baseResult.Mean_s -gt 0) {
            $covResult.Slowdown_x = ("{0:N2}x" -f ($covResult.Mean_s / $baseResult.Mean_s))
        }
        $results.Add($covResult)
    }
}

Write-Host "`n==================== Benchmark Summary ====================" -ForegroundColor Green
$results | Format-Table -AutoSize

if ($CsvPath) {
    $results | Export-Csv -Path $CsvPath -NoTypeInformation -Encoding UTF8
    Write-Host "Saved results to $CsvPath" -ForegroundColor Green
}
