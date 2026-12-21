param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-sample1',
    [int]$TimeoutMinutes = 15
)

# Step 4e failure injection on the device (debug build, EngineDebugActivity, real Binder path).
# Every case works on its own copy of the fixture XMP and must leave the original content intact:
#   kill      the engine process is killed while it writes the candidate (fault.txt write:kill), then a retry works
#   conflict  the XMP changes after it was opened (external edit): nothing may be written over it
#   failwrite the provider fails half way through the publish: the original is restored, the backup is kept
#   unsupported  a sidecar with a module version from the future: the engine refuses, nothing is written
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-edit-failures\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}
function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

$rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
if ((Get-Sha256 $rawLocal) -ne $case.rawSha256 -or (Get-Sha256 $xmpLocal) -ne $case.xmpSha256) { throw 'Fixture does not match fixtures.json' }
$hostRun = Get-ChildItem (Join-Path $local 'host-adapter') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'future-module.xmp') } | Sort-Object Name | Select-Object -Last 1
if (-not $hostRun) { throw 'Run tools\Test-HostAdapter.ps1 first: it writes the future-module.xmp variant' }
$futureLocal = Join-Path $hostRun.FullName 'future-module.xmp'
$raw = Split-Path -Leaf $case.rawPath

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/edit-*.xmp $remote/edit-*.droidtable-bak-*") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
foreach ($name in 'edit-kill.xmp', 'edit-conflict.xmp', 'edit-failwrite.xmp') { Invoke-Adb @('push', $xmpLocal, "$remote/$name") | Out-Null }
Invoke-Adb @('push', $futureLocal, "$remote/edit-unsupported.xmp") | Out-Null

# The debug build's file fault injector: kill the engine process once, at the write stage.
Invoke-Adb @('shell', "run-as $package sh -c 'mkdir -p no_backup/droidtable && echo write:kill > no_backup/droidtable/fault.txt'") | Out-Null

$jobs = @(
    "kill|$raw|edit-kill.xmp|512|exposure=0.5,save",
    "retry|$raw|edit-kill.xmp|512|exposure=0.5,save",
    "conflict|$raw|edit-conflict.xmp|512|exposure=0.5,save,conflict",
    "failwrite|$raw|edit-failwrite.xmp|512|exposure=0.5,save,failwrite",
    "unsupported|$raw|edit-unsupported.xmp|512|exposure=0.5,save"
) -join ';'
Invoke-Adb @('shell', "am force-stop $package") | Out-Null
Invoke-Adb @('logcat', '-G', '16M') | Out-Null
Invoke-Adb @('logcat', '-c') | Out-Null
Invoke-Adb @('shell', "am start -n $package/droidtable.engine.EngineDebugActivity --es jobs '$jobs'") | Out-Null
$log = ''; $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes)
while ([DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Seconds 3
    $log = (Invoke-Adb @('logcat', '-d', '-s', 'DROIDTABLE_E2E:I', '-s', 'AndroidRuntime:E')) -join "`n"
    if ($log -match 'still alive, done') { break }
    if (Test-AppCrash $log) { break } # crashed app process: do not wait out the timeout
}
Set-Content -LiteralPath (Join-Path $run 'logcat.txt') -Value $log -Encoding UTF8
if ($log -notmatch 'still alive, done') {
    $crash = Test-AppCrash $log
    if ($crash) { throw "The device job crashed: $crash (see logcat.txt)" }
    throw 'The device jobs did not finish in time'
}
function Get-Line([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" })[0] }

foreach ($name in 'edit-kill.xmp', 'edit-conflict.xmp', 'edit-failwrite.xmp', 'edit-unsupported.xmp') {
    Invoke-Adb @('pull', "$remote/$name", (Join-Path $run $name)) | Out-Null
}
$backups = @((Invoke-Adb @('shell', "ls $remote 2>/dev/null | grep droidtable-bak; true")) | Where-Object { $_ -match 'droidtable-bak' })
$backupLocal = $null
if ($backups.Count -eq 1) { $backupLocal = Join-Path $run 'backup.xmp'; Invoke-Adb @('pull', "$remote/$($backups[0])", $backupLocal) | Out-Null }

$conflictExpected = [byte[]]([IO.File]::ReadAllBytes($xmpLocal) + [byte]10)
$checks = [ordered]@{}
$checks.killReportedAsWorkerDied = (Get-Line 1) -match 'save=FAILED_UNTOUCHED' -and (Get-Line 1) -match 'worker-died'
$checks.retryAfterKillPublished = (Get-Line 2) -match 'save=PUBLISHED published=true'
$probe = Join-Path $run 'edit-params.bin'
& $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $xmpLocal exposure $probe --priority 0 | Out-Null
& $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $xmpLocal (Join-Path $run 'edit-kill.xmp') --edit-operation exposure --edit-params $probe --instance-priority 0 | Out-Null
$checks.retriedXmpAcceptedByOracle = ($LASTEXITCODE -eq 0)
$checks.conflictDetected = (Get-Line 3) -match 'save=CONFLICT'
$checks.externalChangeKept = [Linq.Enumerable]::SequenceEqual([byte[]][IO.File]::ReadAllBytes((Join-Path $run 'edit-conflict.xmp')), $conflictExpected)
$checks.writeFailureReportedAndRestored = (Get-Line 4) -match 'save=FAILED_AFTER_WRITE' -and (Get-Line 4) -match 'restored=true'
$checks.originalIntactAfterWriteFailure = (Get-Sha256 (Join-Path $run 'edit-failwrite.xmp')) -eq $case.xmpSha256
$checks.backupKeptAfterWriteFailure = ($backups.Count -eq 1) -and $backupLocal -and ((Get-Sha256 $backupLocal) -eq $case.xmpSha256)
$checks.unsupportedHistoryRefused = (Get-Line 5) -match 'save=FAILED_UNTOUCHED' -and (Get-Line 5) -match 'native-error'
$checks.unsupportedSidecarIntact = (Get-Sha256 (Join-Path $run 'edit-unsupported.xmp')) -eq (Get-Sha256 $futureLocal)
$checks.rawUnchangedEverywhere = $log -notmatch 'rawUnchanged=false'
$checks.uiProcessSurvived = $log -match 'still alive, done'
$checks.originalFixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256) -and ((Get-Sha256 $xmpLocal) -eq $case.xmpSha256)

[ordered]@{ fixture = $FixtureId; checks = $checks; jobLines = @(1..5 | ForEach-Object { Get-Line $_ }) } |
    ConvertTo-Json -Depth 6 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
$checks.GetEnumerator() | ForEach-Object { Write-Host ("{0,-34} {1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' })) }
Write-Host "Results: $run"
if (@($checks.Values | Where-Object { -not $_ }).Count) { 1..5 | ForEach-Object { Write-Host (Get-Line $_) }; throw 'At least one failure-injection check failed' }
