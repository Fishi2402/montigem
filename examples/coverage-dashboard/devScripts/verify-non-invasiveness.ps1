<#
.SYNOPSIS
    Verifies byte-for-byte non-invasiveness (TR-5) of generated artifacts (.java and .sql) across source-map modes.

.DESCRIPTION
    Executes the configured MontiGem generator Gradle task (`--rerun`) with template source mapping
    disabled (`OFF`) to establish a SHA-256 baseline snapshot of all emitted `.java` and `.sql` files,
    then re-runs the task for each instrumented mode (`NO_SOURCES`, `INCLUDE_SOURCES`). For every mode,
    the script verifies that the set of generated `.java`/`.sql` files, total byte footprint, and per-file
    SHA-256 hashes match the uninstrumented baseline identically, while counting the emitted companion
    artifacts (`.map`, `_AST.map`, `.incl.json`).

.PARAMETER Task
    Gradle generation task to verify
    (default: :examples:jsweet-test:backend:umlp2java).

.PARAMETER GeneratedDir
    Directory containing the generated sources (`.java`, `.sql`) and companion source-map artifacts
    (default: examples\jsweet-test\backend\build\umlp2java).

.PARAMETER Modes
    Template source-mapping modes to compare against the `OFF` baseline
    (default: @("NO_SOURCES", "INCLUDE_SOURCES")).

.PARAMETER CsvPath
    Optional file path to export the verification summary metrics as CSV (invariant culture).
#>

[CmdletBinding()]
param(
    [ValidateNotNullOrEmpty()]
    [string]$Task = ":examples:jsweet-test:backend:umlp2java",

    [ValidateNotNullOrEmpty()]
    [string]$GeneratedDir = "examples\jsweet-test\backend\build\umlp2java",

    [ValidateNotNullOrEmpty()]
    [string[]]$Modes = @("NO_SOURCES", "INCLUDE_SOURCES"),

    [string]$CsvPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$inv = [System.Globalization.CultureInfo]::InvariantCulture

function Format-Inv {
    param([double]$Value, [string]$Format = "0.000")
    return [string]::Format($inv, "{0:$Format}", $Value)
}

function Resolve-RepoRoot {
    param([string]$StartDir)
    $dir = (Resolve-Path $StartDir).Path
    while ($dir) {
        if ((Test-Path (Join-Path $dir "gradlew.bat")) -or (Test-Path (Join-Path $dir "gradlew"))) {
            return $dir
        }
        $parent = Split-Path -Path $dir -Parent
        if ($parent -eq $dir) { break }
        $dir = $parent
    }
    throw "Could not locate Gradle wrapper in any parent directory of '$StartDir'."
}

function Get-ArtifactSnapshot {
    param([string]$RootDir)

    if (-not (Test-Path $RootDir)) {
        throw "Generated source directory '$RootDir' does not exist."
    }

    $resolvedRoot = (Resolve-Path $RootDir).Path
    $snapshot = @{}
    $files = @(Get-ChildItem -Path $resolvedRoot -Recurse -File |
        Where-Object { $_.Extension -in @(".java", ".sql") } |
        Sort-Object FullName)

    foreach ($file in $files) {
        $relPath = $file.FullName.Substring($resolvedRoot.Length).TrimStart('\', '/')
        $hash = (Get-FileHash -Path $file.FullName -Algorithm SHA256).Hash
        $snapshot[$relPath] = [PSCustomObject]@{
            RelativePath = $relPath
            Extension    = $file.Extension.ToLowerInvariant()
            Hash         = $hash
            Bytes        = [long]$file.Length
        }
    }

    return $snapshot
}

function Get-CompanionCounts {
    param([string]$RootDir)

    $allMaps  = @(Get-ChildItem -Path $RootDir -Recurse -File -Filter "*.map")
    $astMaps  = @($allMaps | Where-Object { $_.Name -like "*_AST.map" })
    $tplMaps  = @($allMaps | Where-Object { $_.Name -notlike "*_AST.map" })
    $inclJson = @(Get-ChildItem -Path $RootDir -Recurse -File -Filter "*.incl.json")

    return [PSCustomObject]@{
        TemplateMaps = $tplMaps.Count
        AstMaps      = $astMaps.Count
        IncludeFiles = $inclJson.Count
    }
}

function Invoke-GeneratorMode {
    param(
        [string]$GradleWrapper,
        [string]$RepoRoot,
        [string]$GradleTask,
        [string]$TargetDir,
        [string]$Mode
    )

    if (Test-Path $TargetDir) {
        Remove-Item -Path $TargetDir -Recurse -Force
    }

    $stdoutLog = [System.IO.Path]::GetTempFileName()
    $stderrLog = [System.IO.Path]::GetTempFileName()
    try {
        $isWin = ($env:OS -eq "Windows_NT") -or [bool](Get-Variable -Name IsWindows -ValueOnly -ErrorAction SilentlyContinue)
        if ($isWin) {
            $filePath = "cmd.exe"
            $argList = @(
                "/d", "/c",
                "`"`"$GradleWrapper`" -p `"$RepoRoot`" $GradleTask --rerun --console=plain -Pumlp.templateSourceMapping=$Mode`""
            )
        } else {
            $filePath = $GradleWrapper
            $argList = @(
                "-p", $RepoRoot,
                $GradleTask,
                "--rerun",
                "--console=plain",
                "-Pumlp.templateSourceMapping=$Mode"
            )
        }

        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $proc = Start-Process -FilePath $filePath `
            -ArgumentList $argList `
            -WorkingDirectory $RepoRoot `
            -NoNewWindow `
            -PassThru `
            -RedirectStandardOutput $stdoutLog `
            -RedirectStandardError $stderrLog
        $null = $proc.Handle
        $proc.WaitForExit()
        $sw.Stop()

        if ($proc.ExitCode -ne 0) {
            $errTail = (Get-Content -Path $stderrLog -Tail 30 -ErrorAction SilentlyContinue) -join "`n"
            $outTail = (Get-Content -Path $stdoutLog -Tail 30 -ErrorAction SilentlyContinue) -join "`n"
            throw "Gradle exited with code $($proc.ExitCode) during mode '$Mode' ($GradleTask).`n--- STDERR ---`n$errTail`n--- STDOUT ---`n$outTail"
        }

        return $sw.Elapsed.TotalSeconds
    } finally {
        Remove-Item -Path $stdoutLog, $stderrLog -Force -ErrorAction SilentlyContinue
    }
}

$isWinHost = ($env:OS -eq "Windows_NT") -or [bool](Get-Variable -Name IsWindows -ValueOnly -ErrorAction SilentlyContinue)
$repoRoot = Resolve-RepoRoot -StartDir $PSScriptRoot
$gradleWrapper = Join-Path $repoRoot $(if ($isWinHost) { "gradlew.bat" } else { "gradlew" })
$resolvedGenDir = if ([System.IO.Path]::IsPathRooted($GeneratedDir)) { $GeneratedDir } else { Join-Path $repoRoot $GeneratedDir }

$results = New-Object System.Collections.Generic.List[object]
$anyFailure = $false

Write-Host "`n[Baseline] Running $Task with -Pumlp.templateSourceMapping=OFF..." -ForegroundColor Cyan
$baseDuration = Invoke-GeneratorMode -GradleWrapper $gradleWrapper -RepoRoot $repoRoot -GradleTask $Task -TargetDir $resolvedGenDir -Mode "OFF"
$baseline = Get-ArtifactSnapshot -RootDir $resolvedGenDir
$baseCompanions = Get-CompanionCounts -RootDir $resolvedGenDir
$baseBytes = [long](($baseline.Values | Measure-Object -Property Bytes -Sum).Sum)
$baseJavaCount = @($baseline.Values | Where-Object { $_.Extension -eq ".java" }).Count
$baseSqlCount  = @($baseline.Values | Where-Object { $_.Extension -eq ".sql" }).Count

Write-Host ("  [OFF] {0} generated files ({1} .java, {2} .sql; {3} bytes) in {4} s | companion files: {5} .map, {6} _AST.map, {7} .incl.json" -f `
    $baseline.Count, $baseJavaCount, $baseSqlCount, $baseBytes, (Format-Inv $baseDuration), `
    $baseCompanions.TemplateMaps, $baseCompanions.AstMaps, $baseCompanions.IncludeFiles) -ForegroundColor DarkGray

$baselineClean = ($baseCompanions.TemplateMaps -eq 0) -and ($baseCompanions.AstMaps -eq 0) -and ($baseCompanions.IncludeFiles -eq 0)
if (-not $baselineClean) {
    $anyFailure = $true
    Write-Host "  [OFF] FAIL: Unexpected companion map artifacts emitted when source mapping is OFF." -ForegroundColor Red
}

$results.Add([PSCustomObject]@{
    Mode           = "OFF"
    Status         = $(if ($baselineClean) { "BASELINE" } else { "FAIL" })
    Duration_s     = Format-Inv $baseDuration
    VerifiedFiles  = $baseline.Count
    JavaFiles      = $baseJavaCount
    SqlFiles       = $baseSqlCount
    TotalBytes     = $baseBytes
    MissingFiles   = 0
    ExtraFiles     = 0
    HashMismatches = 0
    TemplateMaps   = $baseCompanions.TemplateMaps
    AstMaps        = $baseCompanions.AstMaps
    IncludeFiles   = $baseCompanions.IncludeFiles
})

Write-Host "`n[Verify] Comparing instrumented outputs against OFF baseline..." -ForegroundColor Cyan
foreach ($mode in $Modes) {
    $duration = Invoke-GeneratorMode -GradleWrapper $gradleWrapper -RepoRoot $repoRoot -GradleTask $Task -TargetDir $resolvedGenDir -Mode $mode
    $current = Get-ArtifactSnapshot -RootDir $resolvedGenDir
    $companions = Get-CompanionCounts -RootDir $resolvedGenDir
    $currentBytes = [long](($current.Values | Measure-Object -Property Bytes -Sum).Sum)
    $currentJavaCount = @($current.Values | Where-Object { $_.Extension -eq ".java" }).Count
    $currentSqlCount  = @($current.Values | Where-Object { $_.Extension -eq ".sql" }).Count

    $missingFiles   = New-Object System.Collections.Generic.List[string]
    $extraFiles     = New-Object System.Collections.Generic.List[string]
    $hashMismatches = New-Object System.Collections.Generic.List[string]

    foreach ($relPath in $baseline.Keys) {
        if (-not $current.ContainsKey($relPath)) {
            $missingFiles.Add($relPath)
        } elseif ($baseline[$relPath].Hash -ne $current[$relPath].Hash) {
            $hashMismatches.Add($relPath)
        }
    }

    foreach ($relPath in $current.Keys) {
        if (-not $baseline.ContainsKey($relPath)) {
            $extraFiles.Add($relPath)
        }
    }

    $passed = ($missingFiles.Count -eq 0) -and ($extraFiles.Count -eq 0) -and ($hashMismatches.Count -eq 0) -and ($baseBytes -eq $currentBytes)
    $status = if ($passed) { "PASS" } else { "FAIL" }

    if ($passed) {
        Write-Host ("  [{0}] PASS: {1}/{2} generated files ({3} .java, {4} .sql; {5} bytes) byte-for-byte identical in {6} s | emitted {7} .map, {8} _AST.map, {9} .incl.json" -f `
            $mode, $current.Count, $baseline.Count, $currentJavaCount, $currentSqlCount, $currentBytes, (Format-Inv $duration), `
            $companions.TemplateMaps, $companions.AstMaps, $companions.IncludeFiles) -ForegroundColor Green
    } else {
        $anyFailure = $true
        Write-Host ("  [{0}] FAIL: missing={1}, extra={2}, hashMismatches={3} (bytes: {4} vs {5})" -f `
            $mode, $missingFiles.Count, $extraFiles.Count, $hashMismatches.Count, $currentBytes, $baseBytes) -ForegroundColor Red
        foreach ($f in $missingFiles)   { Write-Host "    MISSING : $f" -ForegroundColor Red }
        foreach ($f in $extraFiles)     { Write-Host "    EXTRA   : $f" -ForegroundColor Red }
        foreach ($f in $hashMismatches) { Write-Host "    MISMATCH: $f" -ForegroundColor Red }
    }

    $results.Add([PSCustomObject]@{
        Mode           = $mode
        Status         = $status
        Duration_s     = Format-Inv $duration
        VerifiedFiles  = $current.Count
        JavaFiles      = $currentJavaCount
        SqlFiles       = $currentSqlCount
        TotalBytes     = $currentBytes
        MissingFiles   = $missingFiles.Count
        ExtraFiles     = $extraFiles.Count
        HashMismatches = $hashMismatches.Count
        TemplateMaps   = $companions.TemplateMaps
        AstMaps        = $companions.AstMaps
        IncludeFiles   = $companions.IncludeFiles
    })
}

Write-Host "`n==================== Verification Summary ====================" -ForegroundColor Green
$results | Format-Table -AutoSize

if ($CsvPath) {
    $results | Export-Csv -Path $CsvPath -NoTypeInformation -Encoding UTF8
    Write-Host "Saved verification results to $CsvPath" -ForegroundColor Green
}

if ($anyFailure) {
    throw "Non-invasiveness verification failed for one or more source-map modes."
}
