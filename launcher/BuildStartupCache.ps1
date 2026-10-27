param([Parameter(Mandatory)][string]$Jdk)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$outputRoot = Join-Path $projectRoot 'dist/KernelN64'
$tempRoot = Join-Path $projectRoot 'target/launcher-tmp'
# Cache the desktop runtime without recording application JAR paths. The root
# EXE and extracted portable EXE can then share it from any working directory.
# No ROM, user settings, training run or game data is needed.
$classNames = [Collections.Generic.HashSet[string]]::new()
$desktop = $false
& (Join-Path $Jdk 'bin/jimage.exe') list (Join-Path $outputRoot 'runtime/lib/modules') | ForEach-Object {
    if ($_ -match '^Module: ') { $desktop = $_ -eq 'Module: java.desktop' }
    elseif ($desktop -and $_.Trim().EndsWith('.class') -and $_ -notmatch 'module-info') {
        [void]$classNames.Add($_.Trim().Substring(0, $_.Trim().Length - 6))
    }
}
if ($LASTEXITCODE -ne 0) { throw 'Cannot enumerate the bundled desktop classes' }
$listPath = Join-Path $tempRoot 'startup.classlist'
$classNames | Sort-Object | Set-Content -LiteralPath $listPath -Encoding ascii
$start = [Diagnostics.ProcessStartInfo]::new((Join-Path $outputRoot 'runtime/bin/javaw.exe'))
$start.WorkingDirectory = $outputRoot
$start.Arguments = '-Xshare:dump "-XX:ExtraSharedClassListFile=' + $listPath + '"'
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.WindowStyle = 'Hidden'
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
$process = [Diagnostics.Process]::Start($start)
$stdout = $process.StandardOutput.ReadToEndAsync()
$stderr = $process.StandardError.ReadToEndAsync()
$process.WaitForExit()
$stdout.Result | Set-Content -LiteralPath (Join-Path $tempRoot 'startup-cache-out.log')
$stderr.Result | Set-Content -LiteralPath (Join-Path $tempRoot 'startup-cache-error.log')
if ($process.ExitCode -ne 0 -or -not (Test-Path -LiteralPath (Join-Path $outputRoot 'runtime/bin/server/classes.jsa'))) {
    throw 'Java startup cache creation failed; see target/launcher-tmp/startup-cache-error.log'
}
$process.Dispose()
Write-Output 'Built portable Java startup cache'
