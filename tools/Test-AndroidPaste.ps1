param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $HostRoot 'android-sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # how long to wait for the phone to appear on adb (the USB connection can flap)
    [int]$WaitSeconds = 180,
    # install the existing APK without rebuilding it
    [switch]$SkipBuild
)

# Device check of the Lighttable's copy/paste edit (issue #7, one photo to one photo): installs the debug APK,
# long-presses photo A's tile and taps "Copy edit", then long-presses photo B's tile and taps "Paste edit":
#   1 the confirmation dialog shows Overwrite/Append; choosing Append and tapping Paste shows "Edit pasted onto …"
#     and B's sidecar really contains A's history merged in (XMP oracle on the pulled sidecar)
#   2 a second copy/paste with Overwrite makes B's sidecar history equal A's history (same oracle)
# Evidence goes to compatibility\local\android-paste\<timestamp>\; logcat must show no FATAL EXCEPTION.
# Both sidecars are backed up and restored at the end.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$run = Join-Path $root ('compatibility\local\android-paste\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$log = New-Object System.Collections.Generic.List[string]
function Write-Log([string]$Line) { $log.Add($Line); Write-Host $Line }

function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0 -and ($out -match 'daemon' -or $out -match 'cannot connect')) {
        # the adb daemon flapped (USB): restart it and retry once
        Write-Log 'adb daemon lost, restarting it'
        & $Adb start-server 2>&1 | Out-Null
        Start-Sleep -Seconds 3
        $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        try { $out = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    }
    if ($code -ne 0) { throw "$(Split-Path -Leaf $Exe) $($Arguments -join ' ') failed (exit $code): $($out -join [Environment]::NewLine)" }
    $out
}
function Invoke-Adb([string[]]$Arguments) { Invoke-Native $Adb $Arguments }
$script:device = $null
function Invoke-Phone([string[]]$Arguments) { Invoke-Native $Adb (@('-s', $script:device) + $Arguments) }
function Dump-Ui([string]$Name) {
    $safe = $Name -replace '[^a-zA-Z0-9._-]', '_'
    Invoke-Phone @('shell', "rm -f /sdcard/$safe.xml") | Out-Null
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$safe.xml") | Out-Null
    $local = Join-Path $run "$safe.xml"
    Invoke-Phone @('pull', "/sdcard/$safe.xml", $local) | Out-Null
    [xml](Get-Content $local -Raw)
}
function Find-Node([xml]$Ui, [string]$Text) {
    $Ui.SelectNodes("//node[@text='$Text' or @content-desc='$Text']") | Select-Object -First 1
}
function Center-Of([object]$Node) {
    $b = $Node.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        ,@([int]([int]$Matches[1] + ([int]$Matches[3] - [int]$Matches[1]) / 2), [int]([int]$Matches[2] + ([int]$Matches[4] - [int]$Matches[2]) / 2))
    } else { $null }
}
function Tap-Node([xml]$Ui, [string]$Text, [string]$What) {
    $node = Find-Node $Ui $Text
    if ($node -eq $null) { throw "not found: $What ($Text)" }
    $c = Center-Of $node
    Write-Log "tap $What at $($c[0]),$($c[1])"
    Invoke-Phone @('shell', "input tap $($c[0]) $($c[1])") | Out-Null
    Start-Sleep -Seconds 3
}
function LongPress-Node([xml]$Ui, [string]$Text) {
    $node = Find-Node $Ui $Text
    if ($node -eq $null) { throw "tile not found: $Text" }
    $c = Center-Of $node
    Write-Log "long-press '$Text' at $($c[0]),$($c[1])"
    Invoke-Phone @('shell', "input swipe $($c[0]) $($c[1]) $($c[0]) $($c[1]) 800") | Out-Null
    Start-Sleep -Seconds 2
}
function Find-Tile([string]$Name) {
    for ($pass = 0; $pass -lt 2; $pass++) {
        $ui = Dump-Ui "tiles-p$pass"
        for ($i = 0; $i -lt 20; $i++) {
            $node = Find-Node $ui $Name
            if ($node -ne $null) { return $node }
            Invoke-Phone @('shell', "input swipe 558 $(if ($pass -eq 0) { 1500 } else { 500 }) 558 $(if ($pass -eq 0) { 500 } else { 1500 }) 400") | Out-Null
            Start-Sleep -Seconds 1
            $ui = Dump-Ui "tiles-p$pass-$i"
        }
    }
    return $null
}
function Wait-XPath([string]$Text, [int]$Seconds, [string]$What) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $ui = Dump-Ui "wait-$What"
        if ((Find-Node $ui $Text) -ne $null) { return $ui }
        Start-Sleep -Seconds 3
    }
    throw "timed out waiting for $What"
}
# the TextView of a disabled Compose menu item still reports enabled=true; its clickable ancestor carries the state
function Menu-Item-Enabled([xml]$Ui, [string]$Text) {
    $n = Find-Node $Ui $Text
    if ($n -eq $null) { return $null }
    $p = $n.SelectSingleNode("ancestor::node[@clickable='true'][1]")
    if ($p -eq $null) { return $null }
    return ($p.GetAttribute('enabled') -eq 'true')
}
function Wait-Message([string]$Prefix, [int]$Seconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $ui = Dump-Ui 'message-poll'
        $msg = $ui.SelectNodes("//node[@text and starts-with(@text,'$Prefix')]") | Select-Object -First 1
        if ($msg -ne $null) { Write-Log "message: $($msg.GetAttribute('text'))"; return $msg.GetAttribute('text') }
        Start-Sleep -Seconds 3
    }
    throw "no message starting with '$Prefix' within ${Seconds}s"
}
$script:folder = $null
function Read-Folder([xml]$Ui) {
    $n = $Ui.SelectNodes("//node[@text and starts-with(@text,'Folder: ')]") | Select-Object -First 1
    if ($n -eq $null) { throw 'no "Folder: ..." header on the Lighttable' }
    $script:folder = "/sdcard/" + ($n.GetAttribute('text') -replace '^Folder: ', '')
    Write-Log "app folder: $script:folder"
}
function Folder-Files { @(Invoke-Phone @('shell', 'ls', $script:folder) | ForEach-Object { $_.TrimEnd("`r", "`n") } | Where-Object { $_ }) }

# XMP oracle shared by both paste modes: APPEND merges the source history in, OVERWRITE replaces the history with
# the source's. args: mode source.xmp dest-before.xmp dest-after.xmp
$oracle = Join-Path $run 'paste_oracle.py'
@'
import sys, xml.etree.ElementTree as ET
DT = "{http://darktable.sf.net/}"
RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"
mode, src_path, before_path, after_path = sys.argv[1:5]
def history(path):
    d = ET.parse(path).getroot().find(f".//{RDF}Description[@{DT}xmp_version]")
    seq = d.find(f"{DT}history/{RDF}Seq")
    items = [{k.split("}")[-1]: v for k, v in i.attrib.items()} for i in seq]
    return d, items
src_d, src = history(src_path)
before_d, before = history(before_path)
after_d, after = history(after_path)
def fail(msg): print("ORACLE FAIL: " + msg); sys.exit(1)
if int(after_d.get(DT + "history_end")) != len(after): fail("history_end != item count")
if [i["num"] for i in after] != [str(n) for n in range(len(after))]: fail("nums not renumbered from 0")
src_keys = {(i["operation"], i["multi_priority"]): i for i in src}
before_keys = {(i["operation"], i["multi_priority"]): i for i in before}
if mode == "OVERWRITE":
    if len(after) != len(src): fail(f"overwrite: {len(after)} items, source has {len(src)}")
for key, item in src_keys.items():
    matches = [p for p in after if (p["operation"], p["multi_priority"]) == key]
    if not matches: fail(f"source item {key} missing after {mode.lower()}")
    if matches[-1]["params"] != item["params"] or matches[-1]["blendop_params"] != item["blendop_params"]:
        fail(f"source item {key} params changed after {mode.lower()}")
if mode == "APPEND":
    for key, item in before_keys.items():
        if key in src_keys: continue  # the source's last instance wins
        matches = [p for p in after if (p["operation"], p["multi_priority"]) == key]
        if not matches: fail(f"dest-only item {key} missing after append")
        if matches[-1]["params"] != item["params"]: fail(f"dest-only item {key} params changed")
    if len(after) < len(src): fail("append lost items")
if before == after: fail("the destination history did not change at all")
print(f"ORACLE OK ({mode}): {len(after)} items")
'@ | Set-Content -LiteralPath $oracle -Encoding UTF8

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
$waited = 0
while ($true) {
    $attached = @(Invoke-Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
    $found = $false
    foreach ($line in $attached) {
        $id, $state = $line -split '\s+', 3
        if ($id -like 'emulator-*') { continue }
        if ($state -eq 'unauthorized') { throw "Device $id is unauthorized: unlock the phone and accept the USB debugging prompt." }
        if ($state -ne 'device') { continue }
        if ($id -eq $Serial) { $script:device = $id; $found = $true; break }
        $deviceModel = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
        if ($deviceModel.Trim() -eq $Model) { $script:device = $id; $found = $true; break }
    }
    if ($found) { break }
    if ($waited -ge $WaitSeconds) { throw "Fairphone not found within ${WaitSeconds}s. adb devices: $($attached -join '; ')" }
    Start-Sleep -Seconds 3
    $waited += 3
}
if ($waited -gt 0) { Write-Log "waited ${waited}s for the device" }
Write-Log "device: $script:device"

if (-not $SkipBuild) {
    Write-Log 'Building debug APK...'
    Push-Location $root
    try { Invoke-Native (Join-Path $root 'gradlew.bat') @('assembleDebug', '-q') | Out-Null } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
Invoke-Phone @('install', '-r', $apk) | Out-Null
Invoke-Phone @('shell', 'am', 'force-stop', $package) | Out-Null
Invoke-Phone @('logcat', '-c') | Out-Null
Invoke-Phone @('shell', 'am', 'start', '-n', "$package/droidtable.MainActivity") | Out-Null
Start-Sleep -Seconds 5

$results = New-Object System.Collections.Generic.List[string]
function Check([bool]$Ok, [string]$Name) {
    Write-Log "${Name}: $(if ($Ok) { 'PASS' } else { 'FAIL' })"
    $results.Add("$Name=$(if ($Ok) { 'PASS' } else { 'FAIL' })")
    if (-not $Ok) { throw "check failed: $Name" }
}

$xmpA = $null; $xmpB = $null; $photoA = $null; $photoB = $null
try {
    $light = Wait-XPath 'Lighttable' 60 'Lighttable'
    Read-Folder $light
    $files = Folder-Files
    # primary sidecars only: the RAW (file name minus .xmp) must exist in the folder; duplicates share their RAW
    $xmps = @($files | Where-Object { $_ -match '\.xmp$' -and ($files -contains ($_ -replace '\.xmp$', '')) } | Sort-Object)
    if ($xmps.Count -lt 2) { throw "need two photos with sidecars in $script:folder, found: $($xmps -join ', ')" }
    $xmpA = $xmps[0]; $xmpB = $xmps[1]
    $photoA = $xmpA -replace '\.xmp$', ''
    $photoB = $xmpB -replace '\.xmp$', ''
    Write-Log "copy source: $photoA ($xmpA), paste target: $photoB ($xmpB)"
    $bakA = Join-Path $run 'A.xmp.bak'; $bakB = Join-Path $run 'B.xmp.bak'
    Invoke-Phone @('pull', "$script:folder/$xmpA", $bakA) | Out-Null
    Invoke-Phone @('pull', "$script:folder/$xmpB", $bakB) | Out-Null
    Write-Log "backed up both sidecars"

    # ---- copy A's edit ----
    if ((Find-Tile $photoA) -eq $null) { throw "tile $photoA not on the Lighttable" }
    LongPress-Node (Dump-Ui 'tile-a') $photoA
    $menu = Dump-Ui 'menu-a'
    Check ((Find-Node $menu 'Copy edit') -ne $null) 'the long-press menu has "Copy edit"'
    Check ((Menu-Item-Enabled $menu 'Paste edit') -eq $false) '"Paste edit" is disabled before anything was copied'
    Tap-Node $menu 'Copy edit' 'Copy edit'
    $copiedMsg = Wait-Message 'Edit copied from' 30
    Check ($copiedMsg.Contains($photoA)) "the copy message names the source ($copiedMsg)"

    # ---- paste onto B, APPEND ----
    if ((Find-Tile $photoB) -eq $null) { throw "tile $photoB not on the Lighttable" }
    LongPress-Node (Dump-Ui 'tile-b') $photoB
    $menu = Dump-Ui 'menu-b'
    Check ((Menu-Item-Enabled $menu 'Paste edit') -eq $true) '"Paste edit" is enabled after copying'
    Tap-Node $menu 'Paste edit' 'Paste edit'
    $dialog = Wait-XPath 'Paste edit' 30 'the paste dialog'
    Check ((Find-Node $dialog 'Overwrite') -ne $null) -and ((Find-Node $dialog 'Append') -ne $null) 'the dialog offers Overwrite and Append'
    Tap-Node $dialog 'Append' 'the Append option'
    Tap-Node (Dump-Ui 'dialog-append') 'Paste' 'the Paste button'
    $pastedMsg = Wait-Message 'Edit pasted onto' 60
    Check ($pastedMsg.Contains($photoB)) "the paste message names the target ($pastedMsg)"

    $afterAppend = Join-Path $run 'B-after-append.xmp'
    Invoke-Phone @('pull', "$script:folder/$xmpB", $afterAppend) | Out-Null
    & $python -B $oracle 'APPEND' $bakA $bakB $afterAppend | Out-Null
    Check ($LASTEXITCODE -eq 0) 'B.xmp after the append paste contains the source history merged in (XMP oracle)'

    # ---- copy again, paste OVERWRITE ----
    LongPress-Node (Dump-Ui 'tile-a-2') $photoA
    Tap-Node (Dump-Ui 'menu-a-2') 'Copy edit' 'Copy edit again'
    Wait-Message 'Edit copied from' 30 | Out-Null
    LongPress-Node (Dump-Ui 'tile-b-2') $photoB
    Tap-Node (Dump-Ui 'menu-b-2') 'Paste edit' 'Paste edit again'
    $dialog = Wait-XPath 'Paste edit' 30 'the paste dialog again'
    Tap-Node $dialog 'Overwrite' 'the Overwrite option'
    Tap-Node (Dump-Ui 'dialog-overwrite') 'Paste' 'the Paste button again'
    Wait-Message 'Edit pasted onto' 60 | Out-Null

    $afterOverwrite = Join-Path $run 'B-after-overwrite.xmp'
    Invoke-Phone @('pull', "$script:folder/$xmpB", $afterOverwrite) | Out-Null
    & $python -B $oracle 'OVERWRITE' $bakA $afterAppend $afterOverwrite | Out-Null
    Check ($LASTEXITCODE -eq 0) 'B.xmp after the overwrite paste equals the source history (XMP oracle)'

    $crashes = @(Invoke-Phone @('logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
    Check ($crashes.Count -eq 0) 'no FATAL EXCEPTION in logcat'
} finally {
    if ($xmpA -and $script:folder) {
        Invoke-Phone @('push', (Join-Path $run 'A.xmp.bak'), "$script:folder/$xmpA") | Out-Null
        Write-Log "restored $xmpA"
    }
    if ($xmpB -and $script:folder) {
        Invoke-Phone @('push', (Join-Path $run 'B.xmp.bak'), "$script:folder/$xmpB") | Out-Null
        Write-Log "restored $xmpB"
    }
    $log | Set-Content (Join-Path $run 'result.txt')
}
Write-Log "Results: $run"
$log | Set-Content (Join-Path $run 'result.txt')
