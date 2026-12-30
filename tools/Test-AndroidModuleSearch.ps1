# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    # adb serial of the Fairphone 6; when it is not attached, any device whose model is FP6 is used
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    # the photo to open (its tile must be reachable on the Lighttable by scrolling)
    [string]$Photo = 'IMG_8136.CR2',
    # the module switched on through the search (must be engine-editable on the pinned engine)
    [string]$ActivateTitle = 'Vignette',
    # how long to wait for the phone to appear on adb (the USB connection can flap)
    [int]$WaitSeconds = 180,
    # install the existing APK without rebuilding it
    [switch]$SkipBuild
)

# Device check of the module search (the magnifier button of the Darkroom's module-group row, 2026-12-30), on the
# photo $Photo in the app's current folder:
#   1 the Modules panel shows the group buttons; tapping "Search modules" shows the search field below the icon row,
#     focused (the keyboard comes up)
#   2 typing "rgb" lists "RGB curve" and "RGB levels" as ordinary module cards, and no non-matching card
#   3 clearing the field and typing "vignette" lists the Vignette card
#   4 switching the Vignette card on puts it into the "active modules" group; selecting that group lists it (and
#     selecting a group closes the search field); switching it off again removes it from the active modules
#   5 tapping "Search modules" again closes the field
# Evidence goes to compatibility\local\android-module-search\<timestamp>\; logcat must show no FATAL EXCEPTION.
# The photo's XMP is backed up and restored at the end.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$local = Join-Path $root 'compatibility\local'
$run = Join-Path $local ('android-module-search\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$safe.xml") | Out-Null
    $localFile = Join-Path $run "$safe.xml"
    Invoke-Phone @('pull', "/sdcard/$safe.xml", $localFile) | Out-Null
    [xml](Get-Content $localFile -Raw)
}
function Find-XPath([xml]$Ui, [string]$XPath) { $Ui.SelectNodes($XPath) | Select-Object -First 1 }
# the search field's EditText (the content-desc sits on its child view; text and focus are on the EditText itself)
function Search-Field([xml]$Ui) { Find-XPath $Ui "//node[@class='android.widget.EditText']" }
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
# type via key events (adb "input text" mangled the characters on the Fairphone's keyboard)
function Type-Text([string]$Text) {
    $map = @{}
    foreach ($i in 0..25) { $map[[char](97 + $i)] = "KEYCODE_" + [char](65 + $i) }
    foreach ($i in 0..9) { $map[[char](48 + $i)] = "KEYCODE_$i" }
    $map[' '] = 'KEYCODE_SPACE'
    foreach ($ch in $Text.ToCharArray()) {
        $code = $map[$ch]
        if ($code -eq $null) { throw "no keycode for '$ch'" }
        Invoke-Phone @('shell', 'input', 'keyevent', $code) | Out-Null
        Start-Sleep -Milliseconds 150
    }
    Start-Sleep -Seconds 2
}
function Back { Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null; Start-Sleep -Seconds 2 }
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
# scroll the current scrollable area until $XPath shows; pass 0 swipes up, pass 1 swipes back down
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
function Open-Darkroom {
    $tile = Find-Tile $Photo
    if ($tile -eq $null) { throw "tile $Photo not on the Lighttable" }
    $c = Center-Of $tile
    Write-Log "open tile $Photo at $($c[0]),$($c[1])"
    Tap $c[0] $c[1]
    $dark = Wait-XPath "//node[@content-desc='Modules']" 90 'darkroom'
    Start-Sleep -Seconds 8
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
# all row texts visible in the panel right now (scrolling through it)
function Panel-Texts([xml]$Ui, [int]$Y1 = 2300, [int]$Y2 = 1400) {
    $texts = New-Object System.Collections.Generic.List[string]
    for ($i = 0; $i -lt 12; $i++) {
        foreach ($n in $Ui.SelectNodes('//node[@text]')) { $texts.Add($n.GetAttribute('text')) }
        $before = $Ui.OuterXml.Length
        Invoke-Phone @('shell', "input swipe 558 $Y1 558 $Y2 800") | Out-Null
        Start-Sleep -Seconds 2
        $Ui = Dump-Ui "panel-$i"
        if ($Ui.OuterXml.Length -eq $before) { break }
    }
    $texts | Select-Object -Unique
}

if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }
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
$folderNode = Find-XPath $light "//node[@text and starts-with(@text,'Folder: ')]"
if ($folderNode -eq $null) { throw 'no "Folder: ..." header on the Lighttable' }
$folder = "/sdcard/$($folderNode.GetAttribute('text') -replace '^Folder: ', '')"
Write-Log "app folder: $folder"
$xmpRemote = "$folder/$Photo.xmp"
$xmpBackup = Join-Path $run "$Photo.xmp.bak"
if ((Invoke-Phone @('shell', "ls $folder")) -notcontains "$Photo.xmp") { throw "$Photo.xmp not in the app's folder $folder" }
Invoke-Phone @('pull', $xmpRemote, $xmpBackup) | Out-Null
Write-Log "backed up $xmpRemote"

$results = New-Object System.Collections.Generic.List[string]
function Check([bool]$Ok, [string]$Name) {
    Write-Log "${Name}: $(if ($Ok) { 'PASS' } else { 'FAIL' })"
    $results.Add("$Name=$(if ($Ok) { 'PASS' } else { 'FAIL' })")
    if (-not $Ok) { throw "check failed: $Name" }
}

try {
    $dark = Open-Darkroom
    $panel = Open-Modules-Panel $dark
    Check ((Find-XPath $panel "//node[@content-desc='Search modules']") -ne $null) 'the group row has the "Search modules" button'
    Check ((Find-XPath $panel "//node[@content-desc='module search field']") -eq $null) 'no search field while closed'

    # ---- 1: open the search; the field appears focused ----
    Tap-XPath $panel "//node[@content-desc='Search modules']" 'Search modules'
    Start-Sleep -Seconds 3
    $search = Dump-Ui 'search-open'
    $field = Search-Field $search
    Check ($field -ne $null) 'the search field appears below the group icons'
    Check ($field -ne $null -and $field.GetAttribute('focused') -eq 'true') 'the search field is focused (keyboard shown)'

    # ---- 2: type "rgb" (then tap the preview to hide the keyboard, so the panel can scroll) ----
    Type-Text 'rgb'
    $rgbTyped = Dump-Ui 'search-rgb-typed'
    $fieldAfter = Search-Field $rgbTyped
    Check ($fieldAfter -ne $null -and $fieldAfter.GetAttribute('text') -eq 'rgb') "the field holds the query 'rgb'"
    # hide the soft keyboard (BACK; the IME consumes it, the darkroom stays open) so the layout un-pans and
    # the panel scrolls with full-height swipes
    Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
    Start-Sleep -Seconds 2
    $rgb = Find-Scroll (Dump-Ui 'search-rgb') "//node[@text='RGB curve']" 10
    $rgbTexts = Panel-Texts $rgb
    Write-Log "search 'rgb' rows: $($rgbTexts -join ', ')"
    Check (($rgbTexts -contains 'RGB curve') -and ($rgbTexts -contains 'RGB levels')) "search 'rgb' lists RGB curve and RGB levels"
    Check (($rgbTexts -notcontains 'Exposure') -and ($rgbTexts -notcontains 'Vignette')) 'non-matching modules are not listed'

    # ---- 3: clear, type "vignette" ----
    $fc = Center-Of (Search-Field (Find-Scroll (Dump-Ui 'field-again') "//node[@class='android.widget.EditText']" 6))
    Tap $fc[0] $fc[1]
    Start-Sleep -Seconds 2
    # delete generously (DEL past the start is a no-op) and wait until the field is really empty
    $cleared = $false
    for ($round = 0; $round -lt 4 -and -not $cleared; $round++) {
        for ($i = 0; $i -lt 4; $i++) { Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_DEL') | Out-Null; Start-Sleep -Milliseconds 700 }
        Start-Sleep -Seconds 1
        $fNow = Search-Field (Dump-Ui 'cleared')
        $cleared = ($fNow -ne $null -and $fNow.GetAttribute('text') -eq '')
        Write-Log "clear round $round, field text: '$($fNow.GetAttribute('text'))'"
    }
    Check $cleared 'the query was cleared before typing the next query'
    Type-Text 'vignette'
    Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null # hide the keyboard again
    Start-Sleep -Seconds 2
    $vig = Find-Scroll (Dump-Ui 'search-vignette') "//node[@text='$ActivateTitle']" 10
    $vigTexts = Panel-Texts $vig
    Write-Log "search 'vignette' rows: $($vigTexts -join ', ')"
    Check ($vigTexts -contains $ActivateTitle) "search 'vignette' lists the $ActivateTitle card"
    Check ($vigTexts -notcontains 'RGB curve') 'the previous results are gone after clearing'

    # ---- 4: switch the module on from the search results -> it lands in "active modules" ----
    $panel = Find-Scroll (Dump-Ui 'search-vignette-2') "//node[@content-desc='Switch $ActivateTitle on or off']" 10
    Tap-XPath $panel "//node[@content-desc='Switch $ActivateTitle on or off']" "Switch $ActivateTitle on"
    Start-Sleep -Seconds 3
    # selecting a group closes the search and shows the group (retry with fresh dumps: the layout settles
    # slowly while the keyboard is up)
    $active = $null
    $groupClosed = $false
    for ($attempt = 0; $attempt -lt 4 -and -not $groupClosed; $attempt++) {
        $ui = Dump-Ui "group-tap-$attempt"
        Tap-XPath $ui "//node[@content-desc='Module group: active modules']" 'Module group: active modules'
        Start-Sleep -Seconds 3
        $active = Dump-Ui "active-$attempt"
        $groupClosed = ((Find-XPath $active "//node[@content-desc='module search field']") -eq $null)
    }
    Check $groupClosed 'selecting a group closes the search field'
    $activeTexts = Panel-Texts $active
    Write-Log "active modules rows: $($activeTexts -join ', ')"
    Check (($activeTexts | Where-Object { $_.StartsWith($ActivateTitle) }).Count -gt 0) "the switched-on $ActivateTitle is in the active modules group"
    # and switch it off again
    $panel = Find-Scroll (Dump-Ui 'active-modules-2') "//node[@content-desc='Switch $ActivateTitle on or off']" 10
    Tap-XPath $panel "//node[@content-desc='Switch $ActivateTitle on or off']" "Switch $ActivateTitle off"
    Start-Sleep -Seconds 3
    $active2 = Dump-Ui 'active-modules-after-off'
    $active2Texts = Panel-Texts $active2
    Check (($active2Texts | Where-Object { $_.StartsWith($ActivateTitle) }).Count -eq 0) "after switching off, $ActivateTitle is gone from the active modules"

    # ---- 5: the magnifier toggles the search closed again ----
    $ui5 = Find-Scroll (Dump-Ui 'before-close') "//node[@content-desc='Search modules']" 10
    Tap-XPath $ui5 "//node[@content-desc='Search modules']" 'Search modules'
    Start-Sleep -Seconds 2
    Tap-XPath (Dump-Ui 'search-reopen') "//node[@content-desc='Search modules']" 'Search modules (close)'
    Start-Sleep -Seconds 2
    Check ((Find-XPath (Dump-Ui 'search-closed') "//node[@content-desc='module search field']") -eq $null) 'tapping "Search modules" again closes the field'

    Back-To-Lighttable | Out-Null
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
