param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-masks-8136',
    [int]$MaxDimension = 1024,
    # a quarter of the preview each way, 1080 pixels wide: about what a phone shows at 4x (the engine caps it at 1:1)
    [string]$Screen = '0.375:0.375:0.625:0.625:1080',
    # a small rectangle asked beyond 1:1: the engine caps it at 1:1
    [string]$OneToOne = '0.45:0.45:0.55:0.55:4096',
    [int]$TimeoutMinutes = 20,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# The zoomed view on the phone (protocol 19): through the real Binder path (EngineDebugActivity -> EngineClient ->
# :engine process -> JNI -> dd_host_render_region), on a private copy of a fixture, in one engine process and one
# preview session:
#   1 preview | 2 zoomed screen | 3 zoomed screen again | 4 zoomed screen with an edit (contrast equalizer "clarity")
#   | 5 preview with that edit | 6 preview with the edit changed (mix 1.5) | 7 zoomed screen with it | 8 1:1 zoom
# Checks: every job succeeds; the zoomed renders report their rectangle and the preview size; the repeat (3) is
# pixel-identical to 2 and the edit changes the zoomed render (4 vs 3); the 1:1 render (8) came back smaller than
# asked (capped at 1:1); the RAW and the fixture are unchanged. The times (ms) of each job are printed: 4 is the
# edit's cost while zoomed in (rendered before the preview), 6 the cost of an edit while not zoomed in.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-region\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
Add-Type -AssemblyName PresentationCore

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}

function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

# atrous v2 "clarity" (octaves 7, x = k/5, y[L] 0.6, y[c] 0.55, y[s] 0, thresholds 0) with [Mix], as hex
function Get-AtrousHex([single]$Mix) {
    $p = New-Object byte[] 248
    [Array]::Copy([BitConverter]::GetBytes([int]7), 0, $p, 0, 4)
    for ($c = 0; $c -lt 5; $c++) { for ($k = 0; $k -lt 6; $k++) {
        [Array]::Copy([BitConverter]::GetBytes([single]($k / 5.0)), 0, $p, 4 + ($c * 6 + $k) * 4, 4)
        [Array]::Copy([BitConverter]::GetBytes([single]@(0.6, 0.55, 0.0, 0.0, 0.0)[$c]), 0, $p, 124 + ($c * 6 + $k) * 4, 4)
    } }
    [Array]::Copy([BitConverter]::GetBytes($Mix), 0, $p, 244, 4)
    ($p | ForEach-Object { $_.ToString('x2') }) -join ''
}

function Get-Size([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try { $f = [Windows.Media.Imaging.PngBitmapDecoder]::new($stream, 'PreservePixelFormat', 'OnLoad').Frames[0]; @($f.PixelWidth, $f.PixelHeight) }
    finally { $stream.Dispose() }
}

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }

$rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
if ((Get-Sha256 $rawLocal) -ne $case.rawSha256 -or (Get-Sha256 $xmpLocal) -ne $case.xmpSha256) { throw 'Fixture does not match fixtures.json' }
$raw = Split-Path -Leaf $case.rawPath
$work = 'region-work.xmp'
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/render-*.png $remote/$work") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
Invoke-Adb @('push', $xmpLocal, "$remote/$work") | Out-Null

$clarity = Get-AtrousHex 1.0
$stronger = Get-AtrousHex 1.5
$jobs = @(
    "preview|$raw|$work|$MaxDimension|session",
    "zoom|$raw|$work|$MaxDimension|region=$Screen",
    "zoom-again|$raw|$work|$MaxDimension|region=$Screen",
    "zoom-edit|$raw|$work|$MaxDimension|region=$Screen,op=atrous,params=$clarity",
    "preview-edit|$raw|$work|$MaxDimension|session,op=atrous,params=$clarity",
    "preview-edit2|$raw|$work|$MaxDimension|session,op=atrous,params=$stronger",
    "zoom-edit2|$raw|$work|$MaxDimension|region=$Screen,op=atrous,params=$stronger",
    "zoom-1to1|$raw|$work|$MaxDimension|region=$OneToOne,op=atrous,params=$stronger"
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
$times = [ordered]@{}
foreach ($n in 1..8) {
    $line = Get-Lines $n
    $checks["job${n}Ok"] = $line -match 'outcome=success'
    if ($line -match 'case=(\S+).* ms=(\d+)') { $times["$n-$($Matches[1])"] = [int]$Matches[2] }
    Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null
}
$rect = @{}
foreach ($n in 2, 3, 4, 7, 8) {
    $rect[$n] = if ((Get-Lines $n) -match 'region=([-\d.,E]+)') { [double[]]($Matches[1] -split ',') } else { $null }
}
$preview = Get-Size (Join-Path $run 'render-1.png')
$checks.zoomReportsRectAndPreviewSize = ($rect.Values | Where-Object { -not $_ -or $_.Count -ne 6 -or [int]$_[4] -ne $preview[0] -or [int]$_[5] -ne $preview[1] }).Count -eq 0
$screenWidth = [int]($Screen.Split(':')[4])
$zoom = Get-Size (Join-Path $run 'render-2.png')
$one = Get-Size (Join-Path $run 'render-8.png')
# the asked width, or the image's 1:1 when that is smaller (output pixels per preview width from the capped job 8)
$oneToOneResolution = $one[0] / ($rect[8][2] - $rect[8][0])
$expected = [Math]::Min($screenWidth, $oneToOneResolution * ($rect[2][2] - $rect[2][0]))
$checks.zoomAtScreenWidthOrOneToOne = [Math]::Abs($zoom[0] - $expected) -le 3
$compare = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
$checks.zoomRepeatIdentical = (& $compare -First (Join-Path $run 'render-2.png') -Second (Join-Path $run 'render-3.png')).changedSamples -eq 0
$checks.editChangesZoom = (& $compare -First (Join-Path $run 'render-3.png') -Second (Join-Path $run 'render-4.png')).changedSamples -gt 0
$checks.oneToOneCapped = $one[0] -lt [int]($OneToOne.Split(':')[4]) * 0.95
$checks.rawUnchanged = $log -notmatch 'rawUnchanged=false'
$checks.originalFixtureUnchanged = (Get-Sha256 $rawLocal) -eq $case.rawSha256 -and (Get-Sha256 $xmpLocal) -eq $case.xmpSha256

$failed = 0
foreach ($k in $checks.Keys) {
    $v = [bool]$checks[$k]
    if (-not $v) { $failed++ }
    Write-Host ("{0,-32} {1}" -f $k, $(if ($v) { 'PASS' } else { 'FAIL' }))
}
Write-Host ("sizes: preview {0}x{1}, zoomed screen {2}x{3}, 1:1 {4}x{5}" -f $preview[0], $preview[1], $zoom[0], $zoom[1], $one[0], $one[1])
Write-Host ("ms: " + (($times.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
ConvertTo-Json -InputObject @{ fixture = $FixtureId; checks = $checks; times = $times } -Depth 4 | Set-Content -LiteralPath (Join-Path $run 'results.json') -Encoding UTF8
Write-Host "Results: $run"
if ($failed -gt 0) { exit 1 }
