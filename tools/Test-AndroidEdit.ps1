param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-sample1',
    [int]$MaxDimension = 1024,
    [double]$ExposureDelta = 0.5,
    [int]$TimeoutMinutes = 15,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Step 4d device check: edit and save through the real Binder path (EngineDebugActivity ->
# EngineClient -> :engine process -> JNI -> dd_host_set_module_params / dd_host_write_sidecar).
# Jobs on a private copy of the fixture XMP, in one engine process:
#   1 plain render | 2 render with the edit | 3 save the edit | 4 save again (no-op) | 5 render the saved XMP
# Checks: edit changes pixels; save publishes a verified XMP that the independent Python oracle accepts as
# "original + one exposure edit"; no backup is left; the no-op save writes nothing; the RAW and the original
# fixture files are unchanged; reloading the saved XMP renders like the edit preview.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'darkdroid.app'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-edit\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}
function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }

$rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
if ((Get-Sha256 $rawLocal) -ne $case.rawSha256 -or (Get-Sha256 $xmpLocal) -ne $case.xmpSha256) { throw 'Fixture does not match fixtures.json' }
$raw = Split-Path -Leaf $case.rawPath
$work = 'edit-work.xmp'
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/render-*.png $remote/$work $remote/$work.darkdroid-bak-*") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
Invoke-Adb @('push', $xmpLocal, "$remote/$work") | Out-Null

$delta = $ExposureDelta.ToString([Globalization.CultureInfo]::InvariantCulture)
$jobs = @(
    "plain|$raw|$work|$MaxDimension",
    "edit-preview|$raw|$work|$MaxDimension|exposure=$delta",
    "save|$raw|$work|$MaxDimension|exposure=$delta,save",
    "save-noop|$raw|$work|$MaxDimension|exposure=0,save",
    "reload|$raw|$work|$MaxDimension"
) -join ';'
Invoke-Adb @('shell', "am force-stop $package") | Out-Null
# Heavy fixtures log a lot; keep the first job lines from rotating out of the ring buffer.
Invoke-Adb @('logcat', '-G', '16M') | Out-Null
Invoke-Adb @('logcat', '-c') | Out-Null
Invoke-Adb @('shell', "am start -n $package/darkdroid.engine.EngineDebugActivity --es jobs '$jobs'") | Out-Null
$log = ''; $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes)
while ([DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Seconds 3
    $log = (Invoke-Adb @('logcat', '-d', '-s', 'DARKDROID_E2E:I')) -join "`n"
    if ($log -match 'still alive, done') { break }
}
Set-Content -LiteralPath (Join-Path $run 'logcat.txt') -Value $log -Encoding UTF8
if ($log -notmatch 'still alive, done') { throw 'The device jobs did not finish in time' }

function Get-Line([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" })[0] }
$checks = [ordered]@{}
foreach ($n in 1, 2, 5) { $checks["job$n"] = (Get-Line $n) -match 'outcome=success' }
if (-not ($checks.job1 -and $checks.job2 -and $checks.job5)) {
    1..5 | ForEach-Object { Write-Host (Get-Line $_) }
    throw 'A render job failed; see logcat.txt in the run directory'
}
$saveLine = Get-Line 3; $noopLine = Get-Line 4
$checks.savePublished = $saveLine -match 'save=PUBLISHED published=true'
$checks.saveChangedXmp = $saveLine -match 'xmpChanged=true'
$checks.saveLeftNoBackup = $saveLine -match 'backupsLeft=0'
$checks.rawUnchanged = $log -notmatch 'rawUnchanged=false'
$checks.noopWroteNothing = ($noopLine -match 'save=NO_CHANGES') -and ($noopLine -match 'xmpChanged=false')

$pulled = Join-Path $run 'saved.xmp'
Invoke-Adb @('pull', "$remote/$work", $pulled) | Out-Null
foreach ($n in 1, 2, 5) { Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null }
$remoteBackups = (Invoke-Adb @('shell', "ls $remote 2>/dev/null | grep darkdroid-bak; true")) -join ''
$checks.noBackupFilesRemain = [string]::IsNullOrWhiteSpace($remoteBackups)

# Independent oracle: the saved XMP must be the original plus exactly one exposure edit.
$probe = Join-Path $run 'edit-params.bin'
& $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $xmpLocal exposure $probe --priority 0 | Out-Null
& $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $xmpLocal $pulled --edit-operation exposure --edit-params $probe --instance-priority 0 | Out-Null
$checks.oracleAcceptsSavedXmp = ($LASTEXITCODE -eq 0)

$compare = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
$editVsPlain = & $compare -First (Join-Path $run 'render-1.png') -Second (Join-Path $run 'render-2.png')
$reloadVsPreview = & $compare -First (Join-Path $run 'render-2.png') -Second (Join-Path $run 'render-5.png')
$checks.editChangesPixels = $editVsPlain.changedSamples -gt 0
$checks.reloadEqualsEditPreview = ($reloadVsPreview.changedSamples -eq 0) -or ($reloadVsPreview.maxAbsoluteError16Bit -le 256)
$checks.originalFixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256) -and ((Get-Sha256 $xmpLocal) -eq $case.xmpSha256)

[ordered]@{
    fixture = $FixtureId; exposureDelta = $ExposureDelta; checks = $checks
    editVsPlain = $editVsPlain; reloadVsEditPreview = $reloadVsPreview
    jobLines = @(1..5 | ForEach-Object { Get-Line $_ })
} | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
$checks.GetEnumerator() | ForEach-Object { Write-Host ("{0,-26} {1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' })) }
Write-Host "Results: $run"
if (@($checks.Values | Where-Object { -not $_ }).Count) { throw 'At least one device edit check failed' }
