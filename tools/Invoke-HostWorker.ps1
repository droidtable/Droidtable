param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [Parameter(Mandatory = $true)][string]$RunDirectory,
    [Parameter(Mandatory = $true)][string]$RawPath,
    [Parameter(Mandatory = $true)][string]$SidecarPath,
    [string]$ResourceDirectory,
    [string]$ModuleDirectory,
    # Build tree containing darkdroid-host\ (default: desktop build)
    [string]$BuildDirectory,
    # Directory holding the libdarktable.dll the worker must load (default: desktop install\bin)
    [string]$RuntimeBinDirectory,
    [ValidateRange(0, 32768)][int]$MaxDimension = 2048,
    [ValidateRange(1, 3600)][int]$TimeoutSeconds = 300
)

$ErrorActionPreference = 'Stop'
$HostRoot = [IO.Path]::GetFullPath($HostRoot)
$RunDirectory = [IO.Path]::GetFullPath($RunDirectory)
$RawPath = [IO.Path]::GetFullPath($RawPath)
$SidecarPath = [IO.Path]::GetFullPath($SidecarPath)
if (-not $BuildDirectory) { $BuildDirectory = Join-Path $HostRoot 'build' }
if (-not $RuntimeBinDirectory) { $RuntimeBinDirectory = Join-Path $HostRoot 'install\bin' }
$worker = Join-Path ([IO.Path]::GetFullPath($BuildDirectory)) 'darkdroid-host\darkdroid_host_worker.exe'
$resources = if ($ResourceDirectory) { [IO.Path]::GetFullPath($ResourceDirectory) } else {
    Join-Path $HostRoot 'install\share\darktable'
}
$modules = if ($ModuleDirectory) { [IO.Path]::GetFullPath($ModuleDirectory) } else {
    Join-Path $HostRoot 'install\lib\darktable'
}
foreach ($path in @($worker, $resources, $modules, $RawPath, $SidecarPath)) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Required worker input does not exist: $path" }
}
if (Test-Path -LiteralPath $RunDirectory) { throw "Run directory already exists: $RunDirectory" }
[void](New-Item -ItemType Directory -Path $RunDirectory)

$requestId = [Guid]::NewGuid().ToString('N')
$engineRoot = Join-Path $RunDirectory 'engine'
[void](New-Item -ItemType Directory -Path $engineRoot)
$outputPath = Join-Path $RunDirectory 'render.png'
$requestPath = Join-Path $RunDirectory 'request.json'
$responsePath = Join-Path $RunDirectory 'worker-result.json'
$stdoutPath = Join-Path $RunDirectory 'stdout.log'
$stderrPath = Join-Path $RunDirectory 'stderr.log'
$supervisorPath = Join-Path $RunDirectory 'supervisor.json'
$request = [ordered]@{
    protocolVersion = 1
    requestId = $requestId
    configDirectory = Join-Path $engineRoot 'config'
    cacheDirectory = Join-Path $engineRoot 'cache'
    temporaryDirectory = Join-Path $engineRoot 'tmp'
    resourceDirectory = $resources
    moduleDirectory = $modules
    rawPath = $RawPath
    sidecarPath = $SidecarPath
    outputPath = $outputPath
    maxDimension = $MaxDimension
}
$requestJson = $request | ConvertTo-Json -Depth 4
if ([Text.Encoding]::UTF8.GetByteCount($requestJson) -gt 65536) {
    throw 'Worker request exceeds the 64 KiB protocol limit'
}
$utf8 = New-Object Text.UTF8Encoding($false)
[IO.File]::WriteAllText($requestPath, $requestJson, $utf8)
[IO.File]::WriteAllText($stdoutPath, '', $utf8)
[IO.File]::WriteAllText($stderrPath, '', $utf8)

function Quote-ProcessArgument([string]$Argument) {
    '"' + (($Argument -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"'
}

$info = New-Object Diagnostics.ProcessStartInfo
$info.FileName = $worker
$info.Arguments = '--request ' + (Quote-ProcessArgument $requestPath) +
    ' --result ' + (Quote-ProcessArgument $responsePath)
$info.UseShellExecute = $false
$info.CreateNoWindow = $true
$info.RedirectStandardOutput = $true
$info.RedirectStandardError = $true
$info.WorkingDirectory = $RunDirectory
$oldPath = $env:PATH
$env:PATH = "$([IO.Path]::GetFullPath($RuntimeBinDirectory));$(Join-Path $HostRoot 'msys64\ucrt64\bin');$oldPath"
$process = New-Object Diagnostics.Process
$process.StartInfo = $info
$stopwatch = [Diagnostics.Stopwatch]::StartNew()
$outcome = 'launch-error'
$exitCode = $null
$workerResult = $null
$launchError = $null
$stdoutRead = $null
$stderrRead = $null
try {
    try {
        [void]$process.Start()
    } catch {
        $launchError = $_.Exception.Message
    }
    if (-not $launchError) {
        $stdoutRead = $process.StandardOutput.ReadToEndAsync()
        $stderrRead = $process.StandardError.ReadToEndAsync()
        if ($process.WaitForExit($TimeoutSeconds * 1000)) {
            $exitCode = $process.ExitCode
            $outcome = 'worker-exit'
            if (Test-Path -LiteralPath $responsePath) {
                try {
                    $workerResult = Get-Content -LiteralPath $responsePath -Raw | ConvertFrom-Json
                    if ($workerResult.protocolVersion -ne 1 -or $workerResult.requestId -ne $requestId) {
                        $outcome = 'protocol-error'
                    } elseif ($exitCode -ne 0) {
                        $outcome = 'worker-exit'
                    } elseif ($workerResult.outcome -eq 'invalid-request') {
                        $outcome = 'protocol-error'
                    } elseif ($workerResult.status -ne 0 -or $workerResult.cleanupStatus -ne 0) {
                        $outcome = 'native-error'
                    } else {
                        $outcome = 'success'
                    }
                } catch {
                    $outcome = 'protocol-error'
                    $launchError = "Invalid worker response: $($_.Exception.Message)"
                }
            }
        } else {
            $outcome = 'timeout'
            if (-not $process.HasExited) {
                try {
                    Stop-Process -Id $process.Id -Force -ErrorAction Stop
                } catch {
                    if (-not $process.HasExited) { throw }
                }
                $process.WaitForExit()
            }
            $exitCode = $process.ExitCode
        }
        if ($outcome -ne 'success') {
            if (Test-Path -LiteralPath $outputPath) {
                Remove-Item -LiteralPath $outputPath -Force
            }
            foreach ($artifact in @(Get-ChildItem -LiteralPath $RunDirectory -File |
                    Where-Object { $_.Name -match '^render\.png\.darkdroid-[A-Za-z0-9]{6}$' })) {
                Remove-Item -LiteralPath $artifact.FullName -Force
            }
        }
        $stdoutRead.Result | ForEach-Object { [IO.File]::WriteAllText($stdoutPath, $_, $utf8) }
        $stderrRead.Result | ForEach-Object { [IO.File]::WriteAllText($stderrPath, $_, $utf8) }
    }
} finally {
    $stopwatch.Stop()
    $env:PATH = $oldPath
    $process.Dispose()
}

$result = [ordered]@{
    protocolVersion = 1
    requestId = $requestId
    outcome = $outcome
    workerExitCode = $exitCode
    elapsedMilliseconds = $stopwatch.ElapsedMilliseconds
    workerResult = $workerResult
    launchOrProtocolError = $launchError
    requestPath = $requestPath
    responsePath = $responsePath
    stdoutPath = $stdoutPath
    stderrPath = $stderrPath
    outputPath = $outputPath
}
$result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $supervisorPath -Encoding UTF8
return [pscustomobject]$result
