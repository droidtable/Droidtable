param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$AvdName = 'Darkdroid_Tablet',
    # software rendering is slower but robust; 'host' or 'auto' use the GPU and hung the emulator on this machine
    [string]$Gpu = 'swiftshader_indirect',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # install the debug APK once the emulator has booted
    [switch]$Install,
    [int]$BootTimeoutMinutes = 6
)

# Starts the tablet emulator for checking the large-screen layout (Step 5.0). SDK root, system image and AVD
# live under darkdroid-build (android-sdk\system-images, avd\); the AVD was written by hand because avdmanager
# only sees the user SDK. The emulator is x86_64: the UI runs, the arm64-only engine does not (see docs/development.md).
$ErrorActionPreference = 'Stop'
$sdk = Join-Path $HostRoot 'android-sdk'
$emulator = Join-Path $sdk 'emulator\emulator.exe'
if (-not (Test-Path -LiteralPath $emulator)) { throw "No emulator in $sdk; see docs/development.md" }
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_AVD_HOME = Join-Path $HostRoot 'avd'

$running = @(& $Adb devices | Select-String '^emulator-\d+\s+device')
if (-not $running.Count) {
    Start-Process -FilePath $emulator -ArgumentList @('-avd', $AvdName, '-no-boot-anim', '-no-snapshot-load', '-gpu', $Gpu) -WindowStyle Normal | Out-Null
}
$deadline = [DateTime]::UtcNow.AddMinutes($BootTimeoutMinutes)
$serial = $null
while ([DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Seconds 5
    $line = @(& $Adb devices | Select-String '^(emulator-\d+)\s+device')
    if ($line.Count) {
        $serial = $line[0].Matches[0].Groups[1].Value
        $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        $booted = (& $Adb -s $serial shell getprop sys.boot_completed 2>&1) -match '^1'
        $ErrorActionPreference = $old
        if ($booted) { break }
    }
}
if (-not $serial -or -not $booted) { throw 'The emulator did not finish booting in time' }
Write-Host "Emulator ready: $serial"
if ($Install) {
    & $Adb -s $serial install -r (Join-Path (Split-Path -Parent $PSScriptRoot) 'app\build\outputs\apk\debug\app-debug.apk')
}
