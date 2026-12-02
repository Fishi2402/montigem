# (c) https://github.com/MontiCore/monticore

<#
.SYNOPSIS
    Benchmarks JSweet-Test runtime overhead with -Pcoverage (V8 instrumentation + C8 reporting).

.DESCRIPTION
    Measures `:examples:jsweet-test:frontend:test` in Baseline mode vs. `-Pcoverage` mode
    (Playwright V8 coverage instrumentation), plus the `-Pcoverage`-only C8 report generation
    (`:examples:jsweet-test:frontend:generateC8Report`) and path relativization
    (`:examples:jsweet-test:frontend:relativizeCoveragePaths`) tasks.

    Before each mode's test phase, `:examples:jsweet-test:frontend:buildApp --rerun` is
    executed once (untimed) in the matching configuration so `test` always runs against the
    corresponding Angular build without including app-rebuild time in test measurements.

    Results match the column schema of `devScripts/benchmark/benchmark-coverage.ps1`:
    Task, Mode, Runs, Mean_s, Median_s, StdDev_s, Slowdown_x.

.PARAMETER Warmups
    Number of warm-up iterations discarded before measurement (default: 2).

.PARAMETER Runs
    Number of measured iterations per task/mode (default: 10).

.PARAMETER Mode
    Which configuration(s) to run: Both, Baseline, or Coverage (default: Both).

.PARAMETER CsvPath
    Optional file path to export the summary results as CSV (invariant culture).

.EXAMPLE
    .\examples\coverage-dashboard\devScripts\benchmark-jsweet-test-coverage.ps1
    Runs 2 warm-ups + 10 measured iterations for Baseline vs. Coverage and prints the summary table.

.EXAMPLE
    .\examples\coverage-dashboard\devScripts\benchmark-jsweet-test-coverage.ps1 -CsvPath jsweet-test-overhead.csv
    Runs the full benchmark and exports the summary table to jsweet-test-overhead.csv.
#>

[CmdletBinding()]
param(
    [ValidateRange(0, 20)]
    [int]$Warmups = 2,

    [ValidateRange(1, 100)]
    [int]$Runs = 10,

    [ValidateSet("Both", "Baseline", "Coverage")]
    [string]$Mode = "Both",

    [string]$CsvPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$inv = [System.Globalization.CultureInfo]::InvariantCulture

function Format-Inv {
    param([double]$Value, [string]$Format = "0.000")
    return [string]::Format($inv, "{0:$Format}", $Value)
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
        $fullArgs = @($GradleArgs) + @("--console=plain")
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

$buildAppTask     = ":examples:jsweet-test:frontend:buildApp"
$npmInstallTask   = ":examples:jsweet-test:frontend:npmInstall"
$testTask         = ":examples:jsweet-test:frontend:test"
$c8Task           = ":examples:jsweet-test:frontend:generateC8Report"
$relativizeTask   = ":examples:jsweet-test:frontend:relativizeCoveragePaths"
$v8CoverageDir    = Join-Path $repoRoot "examples\jsweet-test\frontend\build\reports\coverage"

function Clear-V8CoverageDir {
    if (Test-Path $v8CoverageDir) {
        Remove-Item -Path $v8CoverageDir -Recurse -Force
    }
}

function Invoke-BuildAppPrepare {
    param([bool]$WithCoverage)

    $label = if ($WithCoverage) { "Coverage" } else { "Baseline" }
    $prepArgs = @("-p", $repoRoot, $buildAppTask, "--rerun")
    if ($WithCoverage) { $prepArgs += "-Pcoverage" }

    Write-Host "`n[Prepare | $label] Rebuilding Angular app: $gradleWrapper $($prepArgs -join ' ')" -ForegroundColor Cyan
    Invoke-Gradle -GradleArgs $prepArgs -ContextLabel "preparing $buildAppTask ($label)"
}

function Invoke-TaskBenchmark {
    param(
        [string]$TaskName,
        [string]$ModeLabel,
        [string[]]$GradleArgs,
        [scriptblock]$BeforeEachRun = $null
    )

    Write-Host "`n[$TaskName | $ModeLabel] Running: $gradleWrapper $($GradleArgs -join ' ')" -ForegroundColor Cyan

    # Warm-up iterations
    for ($i = 1; $i -le $Warmups; $i++) {
        Write-Host ("  Warm-up {0,2}/{1}..." -f $i, $Warmups) -ForegroundColor DarkGray
        if ($null -ne $BeforeEachRun) { & $BeforeEachRun }
        Invoke-Gradle -GradleArgs $GradleArgs -ContextLabel "warm-up $i ($TaskName, $ModeLabel)"
    }

    # Measured iterations
    $samples = New-Object System.Collections.Generic.List[double]
    for ($i = 1; $i -le $Runs; $i++) {
        if ($null -ne $BeforeEachRun) { & $BeforeEachRun }
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        Invoke-Gradle -GradleArgs $GradleArgs -ContextLabel "run $i ($TaskName, $ModeLabel)"
        $sw.Stop()

        $elapsed = $sw.Elapsed.TotalSeconds
        $samples.Add($elapsed)
        Write-Host ("  Run     {0,2}/{1}: {2,7} s" -f $i, $Runs, (Format-Inv $elapsed))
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
        Mode       = $ModeLabel
        Runs       = $Runs
        Mean_s     = Format-Inv $mean
        Median_s   = Format-Inv $median
        StdDev_s   = Format-Inv $stdDev
        Slowdown_x = "-"
        _MeanRaw   = $mean
    }
}

$results = New-Object System.Collections.Generic.List[object]

$baseTestResult = $null
$covTestResult  = $null
$c8Result       = $null
$relResult      = $null

# 1. Baseline test phase
if ($Mode -in @("Both", "Baseline")) {
    Invoke-BuildAppPrepare -WithCoverage $false

    $baseTestArgs = @("-p", $repoRoot, $testTask, "--rerun", "-x", $buildAppTask, "-x", $npmInstallTask)
    $baseTestResult = Invoke-TaskBenchmark -TaskName $testTask -ModeLabel "Baseline" -GradleArgs $baseTestArgs
    $results.Add($baseTestResult)
}

# 2. Coverage test + C8 report generation phase
if ($Mode -in @("Both", "Coverage")) {
    Invoke-BuildAppPrepare -WithCoverage $true

    $covTestArgs = @("-p", $repoRoot, $testTask, "--rerun", "-Pcoverage", "-x", $buildAppTask, "-x", $npmInstallTask)
    $covTestResult = Invoke-TaskBenchmark `
        -TaskName $testTask `
        -ModeLabel "Coverage" `
        -GradleArgs $covTestArgs `
        -BeforeEachRun { Clear-V8CoverageDir }

    if ($null -ne $baseTestResult -and $baseTestResult._MeanRaw -gt 0) {
        $covTestResult.Slowdown_x = "$(Format-Inv ($covTestResult._MeanRaw / $baseTestResult._MeanRaw) '0.00')x"
    }
    $results.Add($covTestResult)

    # C8 report generation against the fresh V8 coverage directory produced by the last Coverage test run
    $c8Args = @("-p", $repoRoot, $c8Task, "--rerun", "-Pcoverage", "-x", $testTask)
    $c8Result = Invoke-TaskBenchmark -TaskName $c8Task -ModeLabel "Coverage" -GradleArgs $c8Args
    $results.Add($c8Result)

    # Relativize coverage paths against the raw coverage-final.json produced by generateC8Report
    $relArgs = @("-p", $repoRoot, $relativizeTask, "--rerun", "-Pcoverage", "-x", $c8Task, "-x", $testTask)
    $relResult = Invoke-TaskBenchmark -TaskName $relativizeTask -ModeLabel "Coverage" -GradleArgs $relArgs
    $results.Add($relResult)

    # Combined Coverage Total row (test + generateC8Report + relativizeCoveragePaths)
    $totalCovMean = $covTestResult._MeanRaw + $c8Result._MeanRaw + $relResult._MeanRaw
    $totalSlowdown = if ($null -ne $baseTestResult -and $baseTestResult._MeanRaw -gt 0) {
        "$(Format-Inv ($totalCovMean / $baseTestResult._MeanRaw) '0.00')x"
    } else {
        "-"
    }
    $results.Add([PSCustomObject]@{
        Task       = "Total (test + C8)"
        Mode       = "Coverage"
        Runs       = $Runs
        Mean_s     = Format-Inv $totalCovMean
        Median_s   = "-"
        StdDev_s   = "-"
        Slowdown_x = $totalSlowdown
        _MeanRaw   = $totalCovMean
    })
}

# Strip internal _MeanRaw helper before display and CSV export
$exportResults = $results | Select-Object Task, Mode, Runs, Mean_s, Median_s, StdDev_s, Slowdown_x

Write-Host "`n==================== Benchmark Summary ====================" -ForegroundColor Green
$exportResults | Format-Table -AutoSize

if ($CsvPath) {
    $exportResults | Export-Csv -Path $CsvPath -NoTypeInformation -Encoding UTF8
    Write-Host "Saved results to $CsvPath" -ForegroundColor Green
}
