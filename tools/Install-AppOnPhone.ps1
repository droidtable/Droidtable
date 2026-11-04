param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # install the existing APK without rebuilding it
    [switch]$SkipBuild,
    # do not start the app after installing
    [switch]$NoLaunch
)

# Builds the current debug APK (Gradle is incremental, so an up-to-date build is quick) and installs it
# on the Fairphone. Emulators and other devices are ignored; the phone is selected with adb -s.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'darkdroid.app'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'

function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "$(Split-Path -Leaf $Exe) $($Arguments -join ' ') failed (exit $code): $($out -join [Environment]::NewLine)" }
    $out
}

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }

$attached = @(Invoke-Native $Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
$device = $null
foreach ($line in $attached) {
    $id, $state = $line -split '\s+', 3
    if ($id -like 'emulator-*') { continue }
    if ($state -eq 'unauthorized') { throw "Device $id is unauthorized: unlock the phone and accept the USB debugging prompt." }
    if ($state -ne 'device') { continue }
    if ($id -eq $Serial) { $device = $id; break }
    $deviceModel = (Invoke-Native $Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
    if ($deviceModel.Trim() -eq $Model) { $device = $id }
}
if (-not $device) { throw "Fairphone not found (serial $Serial or model $Model). Connect and unlock it with USB debugging on. adb devices: $($attached -join '; ')" }

if (-not $SkipBuild) {
    Write-Host 'Building debug APK...'
    Push-Location $root
    try { Invoke-Native (Join-Path $root 'gradlew.bat') @('assembleDebug', '-q') | Out-Null } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
$built = (Get-Item -LiteralPath $apk).LastWriteTime

Write-Host "Installing $apk (built $built) on $device..."
Invoke-Native $Adb @('-s', $device, 'install', '-r', $apk) | Out-Null
$updated = (Invoke-Native $Adb @('-s', $device, 'shell', 'dumpsys', 'package', $package) | Where-Object { $_ -match 'lastUpdateTime=' } | Select-Object -First 1)
Write-Host "Installed $package on $device ($("$updated".Trim()))"

if (-not $NoLaunch) {
    Invoke-Native $Adb @('-s', $device, 'shell', 'am', 'force-stop', $package) | Out-Null
    Invoke-Native $Adb @('-s', $device, 'shell', 'am', 'start', '-n', "$package/darkdroid.MainActivity") | Out-Null
    Write-Host 'App started.'
}
