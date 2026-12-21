param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-masks-8136',
    [string]$Focus = 'retouch:0',
    [int]$MaxDimension = 512,
    [int]$TimeoutMinutes = 15,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Module focus on the phone (protocol 18): through the real Binder path (EngineDebugActivity -> EngineClient ->
# :engine process -> JNI -> dd_host_set_focus / dd_host_focus_frame), on a private copy of a cropped fixture, in one
# engine process and one preview session:
#   1 mask geometry without focus | 2 mask geometry with retouch in focus (+ focus frame) | 3 preview |
#   4 preview with retouch in focus | 5 preview again without focus
# Checks: both geometries answer; the focused pipe is larger and the plain grid equals the focused grid mapped
# through the focus frame (tools/check_focus.py); the focused preview differs from the plain one; the preview after
# the focus is cleared equals the first one pixel for pixel (no focused cache lines left); the RAW and the fixture
# are unchanged.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-focus\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
$work = 'focus-work.xmp'
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/render-*.png $remote/geometry-*.txt $remote/focus-frame-*.txt $remote/$work") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
Invoke-Adb @('push', $xmpLocal, "$remote/$work") | Out-Null

$jobs = @(
    "geometry|$raw|$work|$MaxDimension|geometry",
    "geometry-focus|$raw|$work|$MaxDimension|geometry,focus=$Focus",
    "preview|$raw|$work|$MaxDimension|session",
    "preview-focus|$raw|$work|$MaxDimension|focus=$Focus",
    "preview-again|$raw|$work|$MaxDimension|session"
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
    if (Test-AppCrash $log) { break }
}
Set-Content -LiteralPath (Join-Path $run 'logcat.txt') -Value $log -Encoding UTF8
if ($log -notmatch 'still alive, done') {
    $crash = Test-AppCrash $log
    if ($crash) { throw "The device job crashed: $crash (see logcat.txt)" }
    throw 'The device jobs did not finish in time'
}

function Get-Lines([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" }) -join "`n" }
$checks = [ordered]@{}
foreach ($n in 1..5) { $checks["job${n}Ok"] = (Get-Lines $n) -match 'outcome=success' }
$checks.rawUnchanged = $log -notmatch 'rawUnchanged=false'

$plain = Join-Path $run 'plain'; $focused = Join-Path $run 'focus'
[void](New-Item -ItemType Directory -Path $plain); [void](New-Item -ItemType Directory -Path $focused)
Invoke-Adb @('pull', "$remote/geometry-1.txt", (Join-Path $plain 'mask-geometry.txt')) | Out-Null
Invoke-Adb @('pull', "$remote/geometry-2.txt", (Join-Path $focused 'mask-geometry.txt')) | Out-Null
Invoke-Adb @('pull', "$remote/focus-frame-2.txt", (Join-Path $focused 'focus-frame.txt')) | Out-Null
foreach ($n in 3, 4, 5) { Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null }

& $python (Join-Path $PSScriptRoot 'check_focus.py') $plain $focused --expect-hidden | Out-Host
$checks.geometryAndFrameAgree = $LASTEXITCODE -eq 0
& $python (Join-Path $PSScriptRoot 'check_mask_preview.py') (Join-Path $run 'render-4.png') --compare (Join-Path $run 'render-3.png') | Out-Host
$checks.focusedPreviewDiffers = $LASTEXITCODE -ne 0
& $python (Join-Path $PSScriptRoot 'check_mask_preview.py') (Join-Path $run 'render-5.png') --compare (Join-Path $run 'render-3.png') | Out-Host
$checks.previewAfterFocusUnchanged = $LASTEXITCODE -eq 0
$checks.originalFixtureUnchanged = (Get-Sha256 $rawLocal) -eq $case.rawSha256 -and (Get-Sha256 $xmpLocal) -eq $case.xmpSha256

$failed = 0
foreach ($k in $checks.Keys) {
    $v = [bool]$checks[$k]
    if (-not $v) { $failed++ }
    Write-Host ("{0,-32} {1}" -f $k, $(if ($v) { 'PASS' } else { 'FAIL' }))
}
ConvertTo-Json -InputObject @{ fixture = $FixtureId; focus = $Focus; checks = $checks } | Set-Content -LiteralPath (Join-Path $run 'results.json') -Encoding UTF8
Write-Host "Results: $run"
if ($failed -gt 0) { exit 1 }
