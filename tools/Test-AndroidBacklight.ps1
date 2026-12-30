param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # slider position to tap, 0..1 (0 = dimmest the slider offers, 1 = full)
    [double]$SliderFraction = 0.29,
    # install the existing APK without rebuilding it
    [switch]$SkipBuild,
    # do not start the app after installing
    [switch]$NoLaunch
)

# Device check of the "Check display backlight" view (settings menu): installs the debug APK, drives the UI with
# uiautomator taps (settings gear -> "Check display backlight" -> slider -> "Use for editing"), and verifies the
# persisted level in shared_prefs/settings.xml via run-as, then clears it with "System default". Evidence goes to
# compatibility\local\android-backlight\<timestamp>\result.txt; the logcat crash check is part of it.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$run = Join-Path $root ('compatibility\local\android-backlight\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$log = New-Object System.Collections.Generic.List[string]
function Write-Log([string]$Line) { $log.Add($Line); Write-Host $Line }

function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "$(Split-Path -Leaf $Exe) $($Arguments -join ' ') failed (exit $code): $($out -join [Environment]::NewLine)" }
    $out
}
function Invoke-Adb([string[]]$Arguments) { Invoke-Native $Adb $Arguments }
function Dump-Ui([string]$Name) {
    Invoke-Adb @('shell', "rm -f /sdcard/$Name.xml") | Out-Null
    Invoke-Adb @('shell', "uiautomator dump /sdcard/$Name.xml") | Out-Null
    $local = Join-Path $run "$Name.xml"
    Invoke-Adb @('pull', "/sdcard/$Name.xml", $local) | Out-Null
    [xml](Get-Content $local -Raw)
}
# Center of the first node whose text or content-desc equals $Pattern; taps it.
function Tap-Node([xml]$Ui, [string]$Pattern) {
    $node = $Ui.SelectNodes("//node[@text='$Pattern' or @content-desc='$Pattern']") | Select-Object -First 1
    if ($node -eq $null) { throw "UI node not found: $Pattern" }
    $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
    $cx = ([int]$Matches[1] + [int]$Matches[3]) / 2; $cy = ([int]$Matches[2] + [int]$Matches[4]) / 2
    Write-Log "tap '$Pattern' at $cx,$cy"
    Invoke-Adb @('shell', "input tap $cx $cy") | Out-Null
    Start-Sleep -Seconds 2
}
function Get-NodeText([xml]$Ui, [string]$Pattern) {
    $node = $Ui.SelectNodes("//node[@text='$Pattern']") | Select-Object -First 1
    if ($node -eq $null) { return $null }
    $node.text
}

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
$attached = @(Invoke-Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
$device = $null
foreach ($line in $attached) {
    $id, $state = $line -split '\s+', 3
    if ($id -like 'emulator-*') { continue }
    if ($state -eq 'unauthorized') { throw "Device $id is unauthorized: unlock the phone and accept the USB debugging prompt." }
    if ($state -ne 'device') { continue }
    if ($id -eq $Serial) { $device = $id; break }
    $deviceModel = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
    if ($deviceModel.Trim() -eq $Model) { $device = $id }
}
if (-not $device) { throw "Fairphone not found (serial $Serial or model $Model). adb devices: $($attached -join '; ')" }
Write-Log "device: $device"

if (-not $SkipBuild) {
    Write-Log 'Building debug APK...'
    Push-Location $root
    try { Invoke-Native (Join-Path $root 'gradlew.bat') @('assembleDebug', '-q') | Out-Null } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
Invoke-Adb @('-s', $device, 'install', '-r', $apk) | Out-Null
Write-Log "installed $apk"
Invoke-Adb @('-s', $device, 'shell', 'am', 'force-stop', $package) | Out-Null
if (-not $NoLaunch) {
    Invoke-Adb @('-s', $device, 'shell', 'am', 'start', '-n', "$package/droidtable.MainActivity") | Out-Null
    Start-Sleep -Seconds 4
}

# settings gear -> "Check display backlight" (wait for the app to come up after the cold start)
$ui1 = $null
for ($i = 0; $i -lt 15; $i++) {
    $ui1 = Dump-Ui 'ui1'
    if (($ui1.SelectNodes("//node[@content-desc='Settings']") | Select-Object -First 1) -ne $null) { break }
    Start-Sleep -Seconds 2
}
Tap-Node $ui1 'Settings'
$ui = Dump-Ui 'ui2'
if ((Get-NodeText $ui 'Check display backlight') -eq $null) { throw 'The settings dialog has no "Check display backlight" button' }
Tap-Node $ui 'Check display backlight'
$ui = Dump-Ui 'ui3'
foreach ($t in @('Check display backlight', 'Use for editing', 'System default', 'black point', 'white')) {
    if ((Get-NodeText $ui $t) -eq $null) { throw "The backlight view misses: $t" }
}
Write-Log 'view open with test strip and slider'

# tap the slider at $SliderFraction and read the percentage label back
$seek = $ui.SelectNodes("//node[contains(@class,'SeekBar')]") | Select-Object -First 1
if ($seek -eq $null) { throw 'slider not found' }
$seek.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
$x = [int]([int]$Matches[1] + ([int]$Matches[3] - [int]$Matches[1]) * $SliderFraction)
$y = ([int]$Matches[2] + [int]$Matches[4]) / 2
Write-Log "slider tap at $x,$y (fraction $SliderFraction)"
Invoke-Adb @('-s', $device, 'shell', "input tap $x $y") | Out-Null
Start-Sleep -Seconds 2
$ui = Dump-Ui 'ui4'
$label = $ui.SelectNodes("//node[@text]") | Where-Object { $_.text -match '^\d+ %$' } | Select-Object -First 1
if ($label -eq $null) { throw 'no percentage label after the slider tap' }
Write-Log "slider label: $($label.text)"
$expected = [int][math]::Round($SliderFraction * 100)
if ([math]::Abs([int]$label.text.TrimEnd(' %') - $expected) -gt 3) { throw "slider label $($label.text) too far from ${expected} %" }

# "Use for editing" persists the level; run-as reads it back
Tap-Node $ui 'Use for editing'
$prefs = (Invoke-Adb @('-s', $device, 'shell', 'run-as', $package, 'cat', 'shared_prefs/settings.xml')) -join "`n"
Write-Log "settings.xml after 'Use for editing':`n$prefs"
if ($prefs -match 'displayBacklight" value="([0-9.]+)"') { $persisted = [double]$Matches[1] } else { throw 'displayBacklight not persisted' }
if ($persisted -lt 0.05 -or $persisted -gt 1.0) { throw "persisted backlight out of range: $persisted" }
Write-Log "persisted displayBacklight=$persisted"

# reopen the view: the slider starts at the persisted level and the status line reports it
Invoke-Adb @('-s', $device, 'shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
Start-Sleep -Seconds 2
Tap-Node (Dump-Ui 'ui5') 'Settings'
Tap-Node (Dump-Ui 'ui6') 'Check display backlight'
$ui = Dump-Ui 'ui7'
$status = $ui.SelectNodes("//node[@text]") | Where-Object { $_.text -match '^Editing uses' } | Select-Object -First 1
if ($status -eq $null) { throw 'no "Editing uses ..." status line on reopen' }
Write-Log "reopened view says: $($status.text)"

# "System default" clears the stored level (NaN reads back as null = system default)
Tap-Node $ui 'System default'
$prefs = (Invoke-Adb @('-s', $device, 'shell', 'run-as', $package, 'cat', 'shared_prefs/settings.xml')) -join "`n"
if ($prefs -notmatch 'displayBacklight" value="NaN"') { throw "System default did not clear the level:`n$prefs" }
Write-Log 'System default cleared displayBacklight (NaN)'

# close the view, then the crash check
Invoke-Adb @('-s', $device, 'shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
Start-Sleep -Seconds 2
$crashes = @(Invoke-Adb @('-s', $device, 'logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
if ($crashes.Count -gt 0) { throw "crashes in logcat: $($crashes -join '; ')" }
Write-Log 'no FATAL EXCEPTION in logcat'

$log | Set-Content (Join-Path $run 'result.txt')
Write-Log "ALL PASS - evidence in $run"
