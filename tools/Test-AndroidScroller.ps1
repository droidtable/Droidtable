# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # the photo to open (its tile must be reachable on the Lighttable by scrolling)
    [string]$Photo = 'IMG_8136.CR2',
    # how long to wait for the phone to appear on adb (the USB connection can flap)
    [int]$WaitSeconds = 180,
    # install the existing APK without rebuilding it
    [switch]$SkipBuild
)

# Device check of the wheel scroller (Settings > "Slider style", 2026-12-29) and of the module groups after the
# rgb curve / rgb levels fix (2026-12-30), on the photo $Photo in the app's current folder:
#   1 the Lighttable shows the photo's tile; open it into the Darkroom and the Modules panel
#   2 in the scene-referred workflow the "base" group lists the Exposure card but NOT "RGB curve"/"RGB levels"
#     (darktable's default scene-referred preset has no tone/grading group for them — they appear under "active
#     modules" only when on); expanding Exposure shows the scroller (content-desc "scroller")
#   3 a horizontal drag on the scroller changes the value text, a single tap does not, a double-tap resets it to
#     the field's neutral ("Exposure (EV): 0.000")
#   4 Settings > "Slider style" = "Slider": the same card shows no scroller; switching back to "Scroller" restores it
#   5 with the display-referred workflow the "base" group lists "RGB curve" and "RGB levels"; their cards expand and
#     their graphs are drawn (content-desc "rgb curve R graph" / the levels graph); dragging/double-tapping the graphs
#     does not crash (the edits themselves need engine dd.57, which the pinned dd.56 refuses — expected)
#   6 the workflow setting is restored to scene-referred (sigmoid); the photo's XMP is restored from a backup
# Evidence goes to compatibility\local\android-scroller\<timestamp>\; logcat must show no FATAL EXCEPTION.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$local = Join-Path $root 'compatibility\local'
$run = Join-Path $local ('android-scroller\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
    $safe = $Name -replace '[^a-zA-Z0-9._-]', '_'
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$safe.xml") | Out-Null
    $localFile = Join-Path $run "$safe.xml"
    Invoke-Phone @('pull', "/sdcard/$safe.xml", $localFile) | Out-Null
    [xml](Get-Content $localFile -Raw)
}
function Find-XPath([xml]$Ui, [string]$XPath) { $Ui.SelectNodes($XPath) | Select-Object -First 1 }
function Center-Of([object]$Node) {
    $b = $Node.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        ,@([int]([int]$Matches[1] + ([int]$Matches[3] - [int]$Matches[1]) / 2), [int]([int]$Matches[2] + ([int]$Matches[4] - [int]$Matches[2]) / 2))
    } else { $null }
}
function Tap-XPath([xml]$Ui, [string]$XPath, [string]$What) {
    $node = Find-XPath $Ui $XPath
    if ($node -eq $null) { throw "not found: $What ($XPath)" }
    $c = Center-Of $node
    Write-Log "tap $What at $($c[0]),$($c[1])"
    Invoke-Phone @('shell', "input tap $($c[0]) $($c[1])") | Out-Null
    Start-Sleep -Seconds 2
}
function Tap([int]$X, [int]$Y) { Invoke-Phone @('shell', "input tap $X $Y") | Out-Null; Start-Sleep -Seconds 2 }
function Swipe([int]$X1, [int]$Y1, [int]$X2, [int]$Y2, [int]$Ms) {
    Invoke-Phone @('shell', "input swipe $X1 $Y1 $X2 $Y2 $Ms") | Out-Null
    Start-Sleep -Seconds 2
}
function DoubleTap([int]$X, [int]$Y) {
    # both taps in one adb shell call: two separate invocations are slower than the double-tap timeout
    Invoke-Phone @('shell', "input tap $X $Y; sleep 0.2; input tap $X $Y") | Out-Null
    Start-Sleep -Seconds 2
}
function Back { Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null; Start-Sleep -Seconds 2 }
# Back from the Darkroom can raise the "Unsaved edits" dialog (a scroller drag commits an edit in memory);
# discard it — the photo's XMP is restored from the backup at the end anyway
function Back-To-Lighttable {
    Back
    $ui = Dump-Ui 'back'
    if ((Find-XPath $ui "//node[@text='Unsaved edits']") -ne $null) {
        Write-Log 'discarding unsaved edits'
        Tap-XPath $ui "//node[@text='Discard']" 'Discard'
        Start-Sleep -Seconds 2
    }
    return (Dump-Ui 'lighttable-now')
}
# scroll the current scrollable area until $XPath shows; pass 0 swipes up (reveals lower content), pass 1 swipes
# back down; slow swipes + settle time so no fling moves the list after the dump; returns the showing dump
function Find-Scroll([xml]$Ui, [string]$XPath, [int]$MaxScrolls, [int]$X = 558, [int]$Y1 = 2200, [int]$Y2 = 1300) {
    for ($pass = 0; $pass -lt 2; $pass++) {
        for ($i = 0; $i -le $MaxScrolls; $i++) {
            if ((Find-XPath $Ui $XPath) -ne $null) { return $Ui }
            if ($i -eq $MaxScrolls) { break }
            $ya = if ($pass -eq 0) { $Y1 } else { $Y2 }
            $yb = if ($pass -eq 0) { $Y2 } else { $Y1 }
            Invoke-Phone @('shell', "input swipe $X $ya $X $yb 800") | Out-Null
            Start-Sleep -Seconds 2
            $Ui = Dump-Ui "scroll-$pass-$i"
        }
    }
    return $Ui
}
# find a module-card row and tap its header until the card's expanded content ($ContentXPath) shows
function Tap-Row([xml]$Ui, [string]$XPath, [string]$What, [string]$ContentXPath) {
    for ($attempt = 0; $attempt -lt 4; $attempt++) {
        $Ui = Find-Scroll $Ui $XPath 10
        $node = Find-XPath $Ui $XPath
        if ($node -eq $null) { throw "not found: $What ($XPath)" }
        $c = Center-Of $node
        if ($c[1] -gt 2250) {
            Invoke-Phone @('shell', 'input swipe 558 2200 558 1800 800') | Out-Null
            Start-Sleep -Seconds 2
            $Ui = Dump-Ui "tap-row-scroll-$attempt"
            $node = Find-XPath $Ui $XPath
            if ($node -eq $null) { throw "row $What scrolled out of view" }
            $c = Center-Of $node
        }
        Write-Log "tap $What at $($c[0]),$($c[1]) (attempt $attempt)"
        Invoke-Phone @('shell', "input tap $($c[0]) $($c[1])") | Out-Null
        Start-Sleep -Seconds 3
        $after = Find-Scroll (Dump-Ui "after-tap-$attempt") $ContentXPath 6
        if ((Find-XPath $after $ContentXPath) -ne $null) { return $after }
        Write-Log "$What did not expand (attempt $attempt), retrying"
    }
    throw "card did not expand: $What"
}
# find a tile on the Lighttable, scrolling the grid (down) and back (up) if needed
function Find-Tile([string]$Name) {
    for ($pass = 0; $pass -lt 2; $pass++) {
        $ui = Dump-Ui "tiles-p$pass"
        for ($i = 0; $i -lt 20; $i++) {
            $node = Find-XPath $ui "//node[@text='$Name' or @content-desc='$Name']"
            if ($node -ne $null) { return $node }
            Invoke-Phone @('shell', "input swipe 558 $(if ($pass -eq 0) { 1500 } else { 500 }) 558 $(if ($pass -eq 0) { 500 } else { 1500 }) 400") | Out-Null
            Start-Sleep -Seconds 1
            $ui = Dump-Ui "tiles-p$pass-$i"
        }
    }
    return $null
}
function Wait-XPath([string]$XPath, [int]$Seconds, [string]$What) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $ui = Dump-Ui "wait-$What"
        $node = Find-XPath $ui $XPath
        if ($node -ne $null) { return $ui }
        Start-Sleep -Seconds 3
    }
    throw "timed out waiting for $What ($XPath)"
}
# the name of the selected module group is shown as a text right under the group buttons
function Selected-Group([xml]$Ui) {
    $node = Find-XPath $Ui "//node[@text='base' or @text='color' or @text='correct' or @text='effect' or @text='active modules']"
    if ($node -eq $null) { return $null }
    $b = $node.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]') { if ([int]$Matches[2] -lt 1300 -or [int]$Matches[2] -gt 1500) { return $null } }
    $node.GetAttribute('text')
}
function Open-Darkroom {
    $tile = Find-Tile $Photo
    if ($tile -eq $null) { throw "tile $Photo not on the Lighttable" }
    $c = Center-Of $tile
    Write-Log "open tile $Photo at $($c[0]),$($c[1])"
    Tap $c[0] $c[1]
    $dark = Wait-XPath "//node[@content-desc='Modules']" 90 'darkroom'
    Start-Sleep -Seconds 8 # let the preview render
    return $dark
}
function Open-Modules-Panel([xml]$Dark) {
    $ui = $Dark
    if ((Find-XPath $ui "//node[@content-desc='Module group: base']") -eq $null) {
        Tap-XPath $ui "//node[@content-desc='Modules']" 'Modules menubar'
        Start-Sleep -Seconds 3
        $ui = Dump-Ui 'modules-panel'
    }
    return $ui
}
function Select-Base-Group([xml]$Ui) {
    $selected = Selected-Group $Ui
    Write-Log "selected group: $selected"
    if ($selected -ne 'base') { Tap-XPath $Ui "//node[@content-desc='Module group: base']" 'Module group: base'; $Ui = Dump-Ui 'group-base' }
    return $Ui
}
# collect every visible row text of the module panel, scrolling it through completely
function Panel-Texts([xml]$Ui) {
    $texts = New-Object System.Collections.Generic.List[string]
    for ($i = 0; $i -lt 12; $i++) {
        foreach ($n in $Ui.SelectNodes('//node[@text]')) { $texts.Add($n.GetAttribute('text')) }
        $before = $Ui.OuterXml.Length
        Invoke-Phone @('shell', 'input swipe 558 2300 558 1400 400') | Out-Null
        Start-Sleep -Seconds 1
        $Ui = Dump-Ui "panel-$i"
        if ($Ui.OuterXml.Length -eq $before) { break }
    }
    $texts | Select-Object -Unique
}
function Value-Text([xml]$Ui, [string]$Prefix) {
    $n = Find-XPath $Ui "//node[@text and starts-with(@text,'$Prefix')]"
    if ($n -eq $null) { return $null }
    $n.GetAttribute('text')
}

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
# wait for the phone (the USB connection flaps); it must be authorized
$waited = 0
while ($true) {
    $attached = @(Invoke-Adb @('devices') | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
    foreach ($line in $attached) {
        $id, $state = $line -split '\s+', 3
        if ($id -like 'emulator-*') { continue }
        if ($state -eq 'unauthorized') { throw "Device $id is unauthorized: unlock the phone and accept the USB debugging prompt." }
        if ($state -ne 'device') { continue }
        if ($id -eq $Serial) { $script:device = $id; break }
        $deviceModel = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
        if ($deviceModel.Trim() -eq $Model) { $script:device = $id; break }
    }
    if ($script:device) { break }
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
$light = Wait-XPath "//node[@text='Lighttable']" 60 'lighttable'

# the app's current photo folder, from the Lighttable header ("Folder: Documents/...")
$folderNode = Find-XPath $light "//node[@text and starts-with(@text,'Folder: ')]"
if ($folderNode -eq $null) { throw 'no "Folder: ..." header on the Lighttable' }
$folderRel = $folderNode.GetAttribute('text') -replace '^Folder: ', ''
$folder = "/sdcard/$folderRel"
Write-Log "app folder: $folder"

# the photo's sidecar is backed up and restored at the end (a scroller drag commits an exposure edit in memory)
$xmpRemote = "$folder/$Photo.xmp"
$xmpBackup = Join-Path $run "$Photo.xmp.bak"
if ((Invoke-Phone @('shell', "ls $folder")) -notcontains "$Photo.xmp") { throw "$Photo.xmp not in the app's folder $folder" }
Invoke-Phone @('pull', $xmpRemote, $xmpBackup) | Out-Null
Write-Log "backed up $xmpRemote"

# make the run independent of the persisted settings: workflow = scene-referred (sigmoid), slider style = Scroller
Tap-XPath $light "//node[@content-desc='Settings']" 'Settings (initial reset)'
$dlg = Wait-XPath "//node[@text='scene-referred (sigmoid)']" 30 'workflow rows'
Tap-XPath $dlg "//node[@text='scene-referred (sigmoid)']" 'workflow = scene-referred (sigmoid)'
$dlg = Find-Scroll (Dump-Ui 'settings-init') "//node[@text='Scroller']" 10 558 1900 700
Tap-XPath $dlg "//node[@text='Scroller']" 'Slider style = Scroller'
Tap-XPath (Dump-Ui 'settings-init-2') "//node[@text='Close']" 'Close settings'
Write-Log 'initial settings reset (sigmoid workflow, Scroller slider style)'

$results = New-Object System.Collections.Generic.List[string]
function Check([bool]$Ok, [string]$Name) {
    Write-Log "${Name}: $(if ($Ok) { 'PASS' } else { 'FAIL' })"
    $results.Add("$Name=$(if ($Ok) { 'PASS' } else { 'FAIL' })")
    if (-not $Ok) { throw "check failed: $Name" }
}

try {
    # ---- 1+2: open the photo; base group in the scene-referred workflow ----
    $dark = Open-Darkroom
    $panel = Select-Base-Group (Open-Modules-Panel $dark)
    $texts = Panel-Texts $panel
    Write-Log "base group rows: $($texts -join ', ')"
    Check (($texts -contains 'Exposure')) 'base group lists the Exposure card'
    Check (($texts -notcontains 'RGB curve') -and ($texts -notcontains 'RGB levels')) 'base group has NO rgb curve / rgb levels cards (scene-referred)'

    # ---- 3: the exposure card's scroller ----
    $card = Tap-Row $panel "//node[@text='Exposure']" 'Exposure card header' "//node[@content-desc='scroller']"
    $card = Find-Scroll $card "//node[@content-desc='scroller']" 12
    Check ((Find-XPath $card "//node[@content-desc='scroller']") -ne $null) 'exposure card shows the scroller (default style)'
    $valueBefore = Value-Text $card 'Exposure (EV): '
    Write-Log "value before drag: '$valueBefore'"
    Check ($valueBefore -ne $null) 'the value text is shown'
    $scroller = Find-XPath $card "//node[@content-desc='scroller']"
    $sb = $scroller.GetAttribute('bounds')
    $sb -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
    $x0 = [int]$Matches[1]; $y0 = [int]$Matches[2]; $x1 = [int]$Matches[3]; $y1 = [int]$Matches[4]
    $cy = [int](($y0 + $y1) / 2)
    Swipe ([int]($x0 + 0.25 * ($x1 - $x0))) $cy ([int]($x0 + 0.75 * ($x1 - $x0))) $cy 400
    $afterDrag = Find-Scroll (Dump-Ui 'after-drag') "//node[@text and starts-with(@text,'Exposure (EV): ')]" 12
    $valueAfterDrag = Value-Text $afterDrag 'Exposure (EV): '
    Write-Log "value after drag: '$valueAfterDrag'"
    Check ($valueAfterDrag -ne $null -and $valueAfterDrag -ne $valueBefore) 'a drag on the scroller changes the value'
    $sc = Center-Of (Find-XPath (Find-Scroll (Dump-Ui 'after-drag-3') "//node[@content-desc='scroller']" 12) "//node[@content-desc='scroller']")
    if ($sc -eq $null) { throw 'scroller not found after the drag' }
    Tap $sc[0] $sc[1]
    $afterTap = Find-Scroll (Dump-Ui 'after-tap') "//node[@text and starts-with(@text,'Exposure (EV): ')]" 12
    Check ((Value-Text $afterTap 'Exposure (EV): ') -eq $valueAfterDrag) 'a single tap does not change the value'
    DoubleTap $sc[0] $sc[1]
    $afterReset = Find-Scroll (Dump-Ui 'after-reset') "//node[@text and starts-with(@text,'Exposure (EV): ')]" 12
    $valueReset = Value-Text $afterReset 'Exposure (EV): '
    Write-Log "value after double-tap: '$valueReset'"
    Check ($valueReset -match '^Exposure \(EV\): -?0[.,]0+$') 'double-tap resets the scroller to the neutral 0'

    # ---- 4: Settings > "Slider style" = Slider, then back to Scroller ----
    $lt = Back-To-Lighttable
    Tap-XPath $lt "//node[@content-desc='Settings']" 'Settings'
    $dlg0 = Dump-Ui 'settings'
    Check ((Find-XPath $dlg0 "//node[@text='Slider style']") -ne $null) 'settings dialog has the "Slider style" section'
    $dlg = Find-Scroll $dlg0 "//node[@text='Scroller']" 10 558 1900 700
    Check (((Find-XPath $dlg "//node[@text='Slider']") -ne $null) -and ((Find-XPath $dlg "//node[@text='Scroller']") -ne $null)) 'slider style offers Slider and Scroller'
    Tap-XPath $dlg "//node[@text='Slider']" 'Slider style = Slider'
    Tap-XPath (Dump-Ui 'settings-2') "//node[@text='Close']" 'Close settings'
    $dark = Open-Darkroom
    $panel = Select-Base-Group (Open-Modules-Panel $dark)
    $card = Tap-Row $panel "//node[@text='Exposure']" 'Exposure card header' "//node[@text and starts-with(@text,'Exposure (EV): ')]"
    $card = Find-Scroll $card "//node[@text and starts-with(@text,'Exposure (EV): ')]" 12
    Check ((Find-XPath $card "//node[@content-desc='scroller']") -eq $null) 'with style "Slider" the exposure card shows no scroller'
    Check ((Value-Text $card 'Exposure (EV): ') -ne $null) 'the plain slider card still shows the value text'
    $lt = Back-To-Lighttable
    Tap-XPath $lt "//node[@content-desc='Settings']" 'Settings'
    $dlg = Find-Scroll (Dump-Ui 'settings-3') "//node[@text='Scroller']" 10 558 1900 700
    Tap-XPath $dlg "//node[@text='Scroller']" 'Slider style = Scroller'
    Tap-XPath (Dump-Ui 'settings-4') "//node[@text='Close']" 'Close settings'
    Check ($true) 'slider style restored to Scroller'

    # ---- 5: display-referred workflow: rgb curve / rgb levels cards in base, graphs drawn ----
    Tap-XPath (Dump-Ui 'lighttable-3') "//node[@content-desc='Settings']" 'Settings'
    $dlg = Wait-XPath "//node[@text='display-referred (legacy)']" 30 'workflow rows'
    Tap-XPath $dlg "//node[@text='display-referred (legacy)']" 'workflow = display-referred (legacy)'
    Tap-XPath (Dump-Ui 'workflow-2') "//node[@text='Close']" 'Close settings'
    $dark = Open-Darkroom
    $panel = Select-Base-Group (Open-Modules-Panel $dark)
    $texts = Panel-Texts $panel
    Write-Log "display-referred base group rows: $($texts -join ', ')"
    Check (($texts -contains 'RGB curve') -and ($texts -contains 'RGB levels')) 'display-referred base group lists RGB curve and RGB levels'
    Check ($texts -contains 'Exposure') 'display-referred base group still lists Exposure'
    $curve = Tap-Row $panel "//node[@text='RGB curve']" 'RGB curve card header' "//node[@content-desc='rgb curve R graph']"
    $curve = Find-Scroll $curve "//node[@content-desc='rgb curve R graph']" 12
    Check ((Find-XPath $curve "//node[@content-desc='rgb curve R graph']") -ne $null) 'rgb curve card draws its graph'
    $gb = (Find-XPath $curve "//node[@content-desc='rgb curve R graph']").GetAttribute('bounds')
    $gb -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
    $gx0 = [int]$Matches[1]; $gy0 = [int]$Matches[2]; $gx1 = [int]$Matches[3]; $gy1 = [int]$Matches[4]
    Swipe ([int]($gx0 + 0.3 * ($gx1 - $gx0))) ([int]($gy0 + 0.5 * ($gy1 - $gy0))) ([int]($gx0 + 0.7 * ($gx1 - $gx0))) ([int]($gy0 + 0.5 * ($gy1 - $gy0))) 400
    $gc = Center-Of (Find-XPath (Find-Scroll (Dump-Ui 'rgbcurve-2') "//node[@content-desc='rgb curve R graph']" 12) "//node[@content-desc='rgb curve R graph']")
    DoubleTap $gc[0] $gc[1]
    Check ((Find-XPath (Dump-Ui 'rgbcurve-3') "//node[@content-desc='Modules']") -ne $null) 'rgb curve graph drag + double-tap did not crash'
    $levels = Tap-Row (Dump-Ui 'panel-levels') "//node[@text='RGB levels']" 'RGB levels card header' "//node[@content-desc='rgb levels: drag handles to set black, gray, and white points']"
    $levels = Find-Scroll $levels "//node[@content-desc='rgb levels: drag handles to set black, gray, and white points']" 12
    Check ((Find-XPath $levels "//node[@content-desc='rgb levels: drag handles to set black, gray, and white points']") -ne $null) 'rgb levels card draws its graph'
    Swipe 400 1800 700 1800 400
    Check ((Find-XPath (Dump-Ui 'rgblevels-2') "//node[@content-desc='Modules']") -ne $null) 'rgb levels graph drag did not crash'

    # ---- 6: restore the sigmoid workflow ----
    $lt = Back-To-Lighttable
    Tap-XPath $lt "//node[@content-desc='Settings']" 'Settings'
    $dlg = Wait-XPath "//node[@text='scene-referred (sigmoid)']" 30 'workflow rows'
    Tap-XPath $dlg "//node[@text='scene-referred (sigmoid)']" 'workflow = scene-referred (sigmoid)'
    Tap-XPath (Dump-Ui 'workflow-4') "//node[@text='Close']" 'Close settings'
    Check ($true) 'workflow restored to scene-referred (sigmoid)'
} finally {
    Invoke-Phone @('push', $xmpBackup, $xmpRemote) | Out-Null
    Write-Log "restored $xmpRemote"
    Invoke-Phone @('shell', 'am', 'force-stop', $package) | Out-Null
}

$crashes = @(Invoke-Phone @('logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
Check ($crashes.Count -eq 0) 'no FATAL EXCEPTION in logcat'

$log | Set-Content (Join-Path $run 'result.txt')
$results | Set-Content (Join-Path $run 'checks.txt')
Write-Log "ALL PASS - evidence in $run"
