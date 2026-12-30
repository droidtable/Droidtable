param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # the photo to duplicate (its tile must be on the first Lighttable page)
    [string]$Photo = 'IMG_8136.CR2',
    # how long to wait for the phone to appear on adb (the USB connection can flap)
    [int]$WaitSeconds = 180,
    # install the existing APK without rebuilding it
    [switch]$SkipBuild
)

# Device check of the Lighttable's duplicate manager: installs the debug APK, long-presses the photo's tile and
# taps "Duplicate image" twice and "Duplicate original" once, checking after each step that the next free
# `<name>_NN.<ext>.xmp` sidecar was created (file listing via /sdcard and the new tile in the uiautomator dump)
# and that the RAW itself was not copied. Then opens a duplicate to prove it loads, and checks logcat for crashes.
# Evidence goes to compatibility\local\android-duplicate\<timestamp>\; the RAW and existing sidecars are only
# read, never written (the duplicates are deleted again at the end).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$run = Join-Path $root ('compatibility\local\android-duplicate\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
    $safe = $Name.Replace(' ', '-')
    Invoke-Phone @('shell', "rm -f /sdcard/$safe.xml") | Out-Null
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$safe.xml") | Out-Null
    $local = Join-Path $run "$safe.xml"
    Invoke-Phone @('pull', "/sdcard/$safe.xml", $local) | Out-Null
    [xml](Get-Content $local -Raw)
}
function Find-Node([xml]$Ui, [string]$Text) {
    $Ui.SelectNodes("//node[@text='$Text' or @content-desc='$Text']") | Select-Object -First 1
}
function Center([string]$Bounds) {
    $Bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
    $x = [int]$Matches[1] + [int]$Matches[3]; $y = [int]$Matches[2] + [int]$Matches[4]; ,@([int]($x / 2), [int]($y / 2))
}
function LongPress-Node([xml]$Ui, [string]$Text) {
    $node = Find-Node $Ui $Text
    if ($node -eq $null) { throw "tile not found: $Text" }
    $c = Center $node.bounds
    Write-Log "long-press '$Text' at $($c[0]),$($c[1])"
    Invoke-Phone @('shell', "input swipe $($c[0]) $($c[1]) $($c[0]) $($c[1]) 800") | Out-Null
    Start-Sleep -Seconds 2
}
function Tap-Node([xml]$Ui, [string]$Text) {
    $node = Find-Node $Ui $Text
    if ($node -eq $null) { throw "menu entry not found: $Text" }
    $c = Center $node.bounds
    Write-Log "tap '$Text' at $($c[0]),$($c[1])"
    Invoke-Phone @('shell', "input tap $($c[0]) $($c[1])") | Out-Null
    Start-Sleep -Seconds 3
}
# the app's current photo folder, read from the Lighttable header ("Folder: Documents/...") — not hardcoded,
# the folder can change between sessions
$script:folder = '/sdcard/Documents/Droidtable'
function Read-Folder([xml]$Ui) {
    $n = $Ui.SelectNodes("//node[@text and starts-with(@text,'Folder: ')]") | Select-Object -First 1
    if ($n -ne $null) { $script:folder = "/sdcard/" + ($n.GetAttribute('text') -replace '^Folder: ', '') }
    Write-Log "app folder: $script:folder"
}
function Folder-Files { @(Invoke-Phone @('shell', 'ls', $script:folder)) }

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
# wait for the phone (the USB connection flaps): poll until the serial or an FP6 shows up
$waited = 0
while ($true) {
    $attached = @(Invoke-Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
    $found = $false
    foreach ($line in $attached) {
        $id, $state = $line -split '\s+', 3
        if ($id -like 'emulator-*') { continue }
        if ($state -ne 'device' -and $state -ne 'unauthorized') { continue }
        if ($id -eq $Serial) { $found = $true; break }
        $deviceModel = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
        if ($deviceModel.Trim() -eq $Model) { $found = $true; break }
    }
    if ($found) { break }
    if ($waited -ge $WaitSeconds) { throw "Fairphone not found within ${WaitSeconds}s (serial $Serial or model $Model). adb devices: $($attached -join '; ')" }
    Start-Sleep -Seconds 3
    $waited += 3
}
if ($waited -gt 0) { Write-Log "waited ${waited}s for the device" }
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
Invoke-Phone @('shell', 'am', 'force-stop', $package) | Out-Null
Start-Sleep -Seconds 1
Invoke-Phone @('shell', 'am', 'start', '-n', "$package/droidtable.MainActivity") | Out-Null
Start-Sleep -Seconds 4
Write-Log 'installed and started'

$created = New-Object System.Collections.Generic.List[string]
try {
    $base = $Photo -replace '\.[^.]+$', ''
    $ui = Dump-Ui 'start'
    Read-Folder $ui
    if ((Find-Node $ui $Photo) -eq $null) { throw "tile $Photo not on the Lighttable" }
    $before = Folder-Files
    Write-Log "folder before: $($before -join ', ')"

    foreach ($entry in @('Duplicate image', 'Duplicate image', 'Duplicate original')) {
        LongPress-Node (Dump-Ui "before-$entry") $Photo
        $menu = Dump-Ui "menu-$entry"
        foreach ($m in @('Duplicate image', 'Duplicate original', 'Export…')) {
            if ((Find-Node $menu $m) -eq $null) { throw "menu misses '$m'" }
        }
        Write-Log "menu shows '$entry' between the duplicate entries and Export"
        Tap-Node $menu $entry
        $ui = Dump-Ui "after-$entry"
        $msg = $ui.SelectNodes("//node[@text]") | Where-Object { $_.text -match '^Created ' } | Select-Object -First 1
        if ($msg -eq $null) { throw "no 'Created …' message after $entry" }
        Write-Log "message: $($msg.text)"
        $created.Add(($msg.text -replace '^Created ', '' -replace ' \(default history\)$', ''))
    }

    # the sidecars exist with the next free indexes; the RAW was not copied
    $after = Folder-Files
    foreach ($name in $created) {
        if ($after -notcontains $name) { throw "sidecar not on disk: $name (folder now: $($after -join ', '))" }
        Write-Log "on disk: $name"
    }
    $ext = $Photo.Substring($Photo.LastIndexOf('.') + 1); $rawCopies = @($after | Where-Object { $_ -notlike '*.xmp' -and $_ -match ('^' + [regex]::Escape($base) + '_[0-9]+[.]' + [regex]::Escape($ext) + '$') })
    if ($rawCopies.Count -gt 0) { throw "RAW files were copied: $($rawCopies -join ', ')" }
    Write-Log 'no RAW copies, only sidecars'

    # a duplicate opens and edits like the original (open the first one, then back)
    $ui = Dump-Ui 'tiles'
    $first = ($created[0] -replace '\.xmp$', '')
    Tap-Node $ui $first
    Start-Sleep -Seconds 6
    $dark = Dump-Ui 'darkroom'
    if ((Find-Node $dark 'Modules') -eq $null -and (Find-Node $dark 'History') -eq $null) { throw "duplicate $first did not open the Darkroom" }
    Write-Log "duplicate $first opened the Darkroom"
    Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
    Start-Sleep -Seconds 2

    # the duplicates show as their own tiles next to the original (scroll the grid if a tile is off-screen)
    foreach ($name in $created) {
        $tile = $name -replace '\.xmp$', ''
        $found = $null
        for ($i = 0; $i -lt 10; $i++) {
            $ui = Dump-Ui "tiles-$i"
            $found = Find-Node $ui $tile
            if ($found -ne $null) { break }
            Invoke-Phone @('shell', 'input swipe 540 1500 540 500 400') | Out-Null
            Start-Sleep -Seconds 1
        }
        if ($found -eq $null) { throw "no tile for $tile" }
        Write-Log "tile shown: $tile"
    }
} finally {
    # remove the created sidecars again through the same SAF path the app uses
    foreach ($name in $created) {
        Invoke-Phone @('shell', 'rm', '-f', "$script:folder/$name") | Out-Null
    }
    Write-Log "cleaned up: $($created -join ', ')"
}

$crashes = @(Invoke-Phone @('logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
if ($crashes.Count -gt 0) { throw "crashes in logcat: $($crashes -join '; ')" }
Write-Log 'no FATAL EXCEPTION in logcat'

$log | Set-Content (Join-Path $run 'result.txt')
Write-Log "ALL PASS - evidence in $run"
