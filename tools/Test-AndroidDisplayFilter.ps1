param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # install the existing APK without rebuilding it
    [switch]$SkipBuild
)

# Device check of the Lighttable's blue-light-filter warning: installs the debug APK and toggles Night Light
# (`settings put secure night_display_activated 0/1`), restarting the app each time and reading the Lighttable's
# uiautomator dump. Filter off -> no warning (even with the phone's night mode / dark theme on, which does not
# change display colors); filter on -> the warning row appears. The setting is restored to its previous value.
# Evidence goes to compatibility\local\android-display-filter\<timestamp>\; the logcat crash check is part of it.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$run = Join-Path $root ('compatibility\local\android-display-filter\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
$script:device = $null
function Invoke-Phone([string[]]$Arguments) { Invoke-Native $Adb (@('-s', $script:device) + $Arguments) }
function Dump-Ui([string]$Name) {
    Invoke-Phone @('shell', "rm -f /sdcard/$Name.xml") | Out-Null
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$Name.xml") | Out-Null
    $local = Join-Path $run "$Name.xml"
    Invoke-Phone @('pull', "/sdcard/$Name.xml", $local) | Out-Null
    Get-Content $local -Raw
}
function Restart-App {
    Invoke-Phone @('shell', 'am', 'force-stop', $package) | Out-Null
    Start-Sleep -Seconds 1
    Invoke-Phone @('shell', 'am', 'start', '-n', "$package/droidtable.MainActivity") | Out-Null
    Start-Sleep -Seconds 4
}
function Warning-Shown([string]$UiDump) { $UiDump -match 'may not be accurate for editing' }
function Set-Secure([string]$Key, [string]$Value) { Invoke-Phone @('shell', 'settings', 'put', 'secure', $Key, $Value) | Out-Null }
function Get-Secure([string]$Key) { ((Invoke-Phone @('shell', 'settings', 'get', 'secure', $Key)) -join ' ').Trim() }

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
$attached = @(Invoke-Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
foreach ($line in $attached) {
    $id, $state = $line -split '\s+', 3
    if ($id -like 'emulator-*') { continue }
    if ($state -eq 'unauthorized') { throw "Device $id is unauthorized: unlock the phone and accept the USB debugging prompt." }
    if ($state -ne 'device') { continue }
    if ($id -eq $Serial) { $script:device = $id; break }
    $deviceModel = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
    if ($deviceModel.Trim() -eq $Model) { $script:device = $id }
}
if (-not $script:device) { throw "Fairphone not found (serial $Serial or model $Model). adb devices: $($attached -join '; ')" }
Write-Log "device: $script:device"

if (-not $SkipBuild) {
    Write-Log 'Building debug APK...'
    Push-Location $root
    try { Invoke-Native (Join-Path $root 'gradlew.bat') @('assembleDebug', '-q') | Out-Null } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
Invoke-Phone @('install', '-r', $apk) | Out-Null
Write-Log "installed $apk"

# the keys the warning watches, each toggled on its own; all previous values are restored afterwards
$keys = @('night_display_activated', 'accessibility_display_daltonizer_enabled', 'accessibility_display_inversion_enabled')
$previous = @{}
foreach ($k in $keys) { $previous[$k] = Get-Secure $k }
Write-Log "previous: $($keys | ForEach-Object { "$_=$($previous[$_])" } | Out-String) (night mode / dark theme stays untouched)"
try {
    foreach ($k in $keys) { Set-Secure $k '0' }
    Restart-App
    if (Warning-Shown (Dump-Ui 'all-off')) { throw 'warning shown although every color-shift switch is off' }
    Write-Log 'all color-shift switches off: no warning on the Lighttable'

    foreach ($k in $keys) {
        Set-Secure $k '1'
        Restart-App
        if (-not (Warning-Shown (Dump-Ui "on-$k"))) { throw "no warning although $k is on" }
        Write-Log "$k on: warning shown on the Lighttable"
        if ($k -eq 'night_display_activated') {
            Invoke-Phone @('shell', 'screencap', '-p', '/sdcard/filter-on.png') | Out-Null
            Invoke-Phone @('pull', '/sdcard/filter-on.png', (Join-Path $run 'filter-on.png')) | Out-Null
        }
        Set-Secure $k '0'
    }

    Restart-App
    if (Warning-Shown (Dump-Ui 'all-off-again')) { throw 'warning still shown after every switch was turned off again' }
    Write-Log 'all off again: warning gone'
} finally {
    foreach ($k in $keys) { if ($previous[$k] -match '^[01]$') { Set-Secure $k $previous[$k] } }
}

$crashes = @(Invoke-Phone @('logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
if ($crashes.Count -gt 0) { throw "crashes in logcat: $($crashes -join '; ')" }
Write-Log 'no FATAL EXCEPTION in logcat'

$log | Set-Content (Join-Path $run 'result.txt')
Write-Log "ALL PASS - evidence in $run"
