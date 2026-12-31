# Automated version of docs/manual-checks.md section 17: the always-on RAW module cards
# (rawprepare, demosaic, colorin, colorout) on a CR2 and a CR3, incl. save and an Adobe RGB export.
# Drives the real Compose UI via uiautomator, like Test-AndroidScroller.ps1. ASCII only (PS 5.1).
# NOTE: ui dumps are passed around as FILE PATHS (strings), never as [xml] objects:
# PS 5.1 can sporadically stringify XmlElement/XmlDocument when they cross a function
# boundary, which crashed an earlier run inside Y-Of. Each helper loads the dump file
# locally and returns only strings/ints/bools.
# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$Serial = '22034854',
    [string]$Model = 'FP6',
    [string]$Cr2 = 'IMG_8136.CR2',
    [string]$Cr3 = 'Canon_EOS_R6_RAW.CR3',
    [int]$WaitSeconds = 180,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$root = 'D:\privat\Programming\droidtable\Droidtable'
$package = 'droidtable.app.debug'
$apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
$local = Join-Path $root 'compatibility\local'
$run = Join-Path $local ('android-rawmodules\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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

# dump the UI and return the LOCAL FILE PATH of the xml
function Dump-Ui([string]$Name) {
    $safe = $Name -replace '[^a-zA-Z0-9._-]', '_'
    Invoke-Phone @('shell', "uiautomator dump /sdcard/$safe.xml") | Out-Null
    $localFile = Join-Path $run "$safe.xml"
    Invoke-Phone @('pull', "/sdcard/$safe.xml", $localFile) | Out-Null
    $localFile
}
# all queries below take a dump path and return plain data only
function Ui-Has([string]$Path, [string]$XPath) {
    $x = [xml](Get-Content $Path -Raw)
    $null -ne $x.SelectSingleNode($XPath)
}
function Ui-Text([string]$Path, [string]$XPath) {
    $x = [xml](Get-Content $Path -Raw)
    $n = $x.SelectSingleNode($XPath)
    if ($null -eq $n) { return $null }
    $n.GetAttribute('text')
}
function Ui-Bounds([string]$Path, [string]$XPath) {
    $x = [xml](Get-Content $Path -Raw)
    $n = $x.SelectSingleNode($XPath)
    if ($null -eq $n) { return $null }
    $n.GetAttribute('bounds')
}
function Bounds-Center([string]$B) {
    if ($B -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        ,@([int]([int]$Matches[1] + ([int]$Matches[3] - [int]$Matches[1]) / 2), [int]([int]$Matches[2] + ([int]$Matches[4] - [int]$Matches[2]) / 2))
    } else { $null }
}
function Ui-Center([string]$Path, [string]$XPath) { Bounds-Center (Ui-Bounds $Path $XPath) }
function Ui-Y([string]$Path, [string]$XPath) {
    $b = Ui-Bounds $Path $XPath
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') { ,@([int]$Matches[2], [int]$Matches[4]) } else { $null }
}
function Ui-Texts([string]$Path) {
    $x = [xml](Get-Content $Path -Raw)
    @($x.SelectNodes('//node[@text]') | ForEach-Object { $_.GetAttribute('text') })
}
function Ui-Descs([string]$Path) {
    $x = [xml](Get-Content $Path -Raw)
    @($x.SelectNodes('//node[@content-desc]') | ForEach-Object { $_.GetAttribute('content-desc') })
}
function Tap-XPath([string]$Path, [string]$XPath, [string]$What) {
    $c = Ui-Center $Path $XPath
    if ($c -eq $null) { throw "not found: $What ($XPath)" }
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
    Invoke-Phone @('shell', "input tap $X $Y; sleep 0.2; input tap $X $Y") | Out-Null
    Start-Sleep -Seconds 2
}
function Back { Invoke-Phone @('shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null; Start-Sleep -Seconds 2 }
function Back-To-Lighttable {
    Back
    $ui = Dump-Ui 'back'
    if (Ui-Has $ui "//node[@text='Unsaved edits']") {
        Write-Log 'unsaved-edits dialog: Discard'
        Tap-XPath $ui "//node[@text='Discard']" 'Discard'
        Start-Sleep -Seconds 2
    }
    Dump-Ui 'lighttable-now'
}
# scroll the module panel until $XPath shows; returns the path of the showing dump
function Find-Scroll([string]$Path, [string]$XPath, [int]$MaxScrolls, [int]$X = 558, [int]$Y1 = 2200, [int]$Y2 = 1300) {
    for ($pass = 0; $pass -lt 2; $pass++) {
        for ($i = 0; $i -le $MaxScrolls; $i++) {
            if (Ui-Has $Path $XPath) { return $Path }
            if ($i -eq $MaxScrolls) { break }
            $ya = if ($pass -eq 0) { $Y1 } else { $Y2 }
            $yb = if ($pass -eq 0) { $Y2 } else { $Y1 }
            Invoke-Phone @('shell', "input swipe $X $ya $X $yb 700") | Out-Null
            Start-Sleep -Seconds 2
            $Path = Dump-Ui "scroll-$pass-$i"
        }
    }
    return $Path
}
# expand a module card by tapping its header until $ContentXPath shows; returns dump path
function Tap-Row([string]$Path, [string]$XPath, [string]$What, [string]$ContentXPath) {
    for ($attempt = 0; $attempt -lt 4; $attempt++) {
        $Path = Find-Scroll $Path $XPath 12
        $c = Ui-Center $Path $XPath
        if ($c -eq $null) { throw "not found: $What ($XPath)" }
        Write-Log "tap $What at $($c[0]),$($c[1]) (attempt $attempt)"
        Invoke-Phone @('shell', "input tap $($c[0]) $($c[1])") | Out-Null
        Start-Sleep -Seconds 3
        $after = Find-Scroll (Dump-Ui "after-tap-$attempt") $ContentXPath 8
        if (Ui-Has $after $ContentXPath) { return $after }
        Write-Log "$What did not expand (attempt $attempt), retrying"
    }
    throw "card did not expand: $What"
}
# returns the path of a dump showing the tile, or $null
function Find-Tile([string]$Name) {
    for ($pass = 0; $pass -lt 2; $pass++) {
        $p = Dump-Ui "tiles-p$pass"
        for ($i = 0; $i -lt 20; $i++) {
            if (Ui-Has $p "//node[@text='$Name' or @content-desc='$Name']") { return $p }
            Invoke-Phone @('shell', "input swipe 558 $(if ($pass -eq 0) { 1500 } else { 500 }) 558 $(if ($pass -eq 0) { 500 } else { 1500 }) 400") | Out-Null
            Start-Sleep -Seconds 1
            $p = Dump-Ui "tiles-p$pass-$i"
        }
    }
    return $null
}
function Wait-XPath([string]$XPath, [int]$Seconds, [string]$What) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $p = Dump-Ui "wait-$What"
        if (Ui-Has $p $XPath) { return $p }
        Start-Sleep -Seconds 3
    }
    throw "timed out waiting for $What ($XPath)"
}
function Wait-Status([string]$Pattern, [int]$Seconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $p = Dump-Ui 'status'
        $t = Ui-Text $p "//node[@text and contains(@text,'$Pattern')]"
        if ($t) { Write-Log "status: $t"; return $t }
        Start-Sleep -Seconds 3
    }
    throw "timed out waiting for status '$Pattern'"
}
function Open-Darkroom([string]$Photo) {
    $tile = Find-Tile $Photo
    if ($tile -eq $null) { throw "tile $Photo not on the Lighttable" }
    $c = Ui-Center $tile "//node[@text='$Photo' or @content-desc='$Photo']"
    Write-Log "open tile $Photo at $($c[0]),$($c[1])"
    Tap $c[0] $c[1]
    $dark = Wait-XPath "//node[@content-desc='Modules']" 90 'darkroom'
    Wait-Status 'px,' 120 | Out-Null   # preview rendered (status line shows dimensions)
    Start-Sleep -Seconds 3
    return $dark
}
function Open-Modules-Panel([string]$Dark) {
    $p = $Dark
    if (-not (Ui-Has $p "//node[@content-desc='Module group: active modules']")) {
        Tap-XPath $p "//node[@content-desc='Modules']" 'Modules menubar'
        Start-Sleep -Seconds 3
        $p = Dump-Ui 'modules-panel'
    }
    return $p
}
function Select-Active-Group([string]$Ui) {
    Tap-XPath $Ui "//node[@content-desc='Module group: active modules']" 'Module group: active modules'
    Dump-Ui 'group-active'
}
# all visible texts/descs of the module panel, scrolled through completely
function Panel-Texts([string]$Path) {
    $texts = New-Object System.Collections.Generic.List[string]
    $descs = New-Object System.Collections.Generic.List[string]
    for ($i = 0; $i -lt 16; $i++) {
        foreach ($t in Ui-Texts $Path) { $texts.Add($t) }
        foreach ($d in Ui-Descs $Path) { $descs.Add($d) }
        $before = (Get-Item $Path).Length
        Invoke-Phone @('shell', 'input swipe 558 2300 558 1400 400') | Out-Null
        Start-Sleep -Seconds 1
        $Path = Dump-Ui "panel-$i"
        if ((Get-Item $Path).Length -eq $before) { break }
    }
    return @{ texts = @($texts | Select-Object -Unique); descs = @($descs | Select-Object -Unique) }
}
function Value-Text([string]$Path, [string]$Prefix) {
    Ui-Text $Path "//node[@text and starts-with(@text,'$Prefix')]"
}
# open a choice (dropdown) row: tap the button just below the label; returns the menu dump path
function Open-Choice([string]$Path, [string]$Label, [string]$CurrentValue) {
    $Path = Find-Scroll $Path "//node[@text='$Label']" 12
    $ly = Ui-Y $Path "//node[@text='$Label']"
    if ($ly -eq $null) { throw "choice label not found: $Label" }
    $btnXp = "//node[@text='$CurrentValue' and @clickable='false']"
    if ($CurrentValue -and (Ui-Has $Path $btnXp)) {
        $c = Ui-Center $Path $btnXp
        Write-Log "open dropdown '$Label' (current '$CurrentValue') at $($c[0]),$($c[1])"
        Tap $c[0] $c[1]
    } else {
        Write-Log "open dropdown '$Label' below label at 558,$([int]($ly[1]) + 45)"
        Tap 558 ([int]($ly[1]) + 45)
    }
    Start-Sleep -Seconds 2
    Dump-Ui "menu-$Label"
}
# tap a dropdown menu item, scrolling the menu if needed
function Tap-Menu-Item([string]$Path, [string]$Item, [string]$MustNotContain) {
    for ($i = 0; $i -le 10; $i++) {
        if (Ui-Has $Path "//node[@text='$Item']") {
            if ($MustNotContain -and (Ui-Has $Path "//node[@text='$MustNotContain']")) { throw "menu must not contain '$MustNotContain' but it does" }
            $c = Ui-Center $Path "//node[@text='$Item']"
            Write-Log "menu tap '$Item' at $($c[0]),$($c[1])"
            Tap $c[0] $c[1]
            return
        }
        Invoke-Phone @('shell', 'input swipe 558 2200 558 1200 300') | Out-Null
        Start-Sleep -Seconds 1
        $Path = Dump-Ui "menu-scroll-$i"
    }
    throw "menu item not found: $Item"
}
# find the scroller canvas (content-desc='scroller') near a value-text row; returns its bounds string
function Find-Scroller-Near([string]$Path, [string]$RowXPath) {
    $Path = Find-Scroll $Path $RowXPath 12
    $ry = Ui-Y $Path $RowXPath
    if ($ry -eq $null) { throw "slider row not found: $RowXPath" }
    $x = [xml](Get-Content $Path -Raw)
    foreach ($n in $x.SelectNodes("//node[@content-desc='scroller']")) {
        $b = $n.GetAttribute('bounds')
        if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            $y0 = [int]$Matches[2]; $y1 = [int]$Matches[4]
            if ($y0 -ge $ry[0] - 10 -and $y0 -le $ry[1] + 20) { return $b }
        }
    }
    # fall back: first scroller on screen
    Ui-Bounds $Path "//node[@content-desc='scroller']"
}
function Drag-Scroller([string]$Bounds, [double]$Fraction) {
    $Bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]' | Out-Null
    $x0 = [int]$Matches[1]; $y0 = [int]$Matches[2]; $x1 = [int]$Matches[3]; $y1 = [int]$Matches[4]
    $cy = [int](($y0 + $y1) / 2)
    $xa = [int]($x0 + (1.0 - $Fraction) * ($x1 - $x0)); $xb = [int]($x0 + $Fraction * ($x1 - $x0))
    Swipe $xa $cy $xb $cy 400
}

$results = New-Object System.Collections.Generic.List[string]
function Check([bool]$Ok, [string]$Name) {
    Write-Log "${Name}: $(if ($Ok) { 'PASS' } else { 'FAIL' })"
    $results.Add("$Name=$(if ($Ok) { 'PASS' } else { 'FAIL' })")
    if (-not $Ok) { throw "check failed: $Name" }
}

# embedded structural sidecar check: last history item per operation must carry the expected field value
$sidecarChecker = Join-Path $run 'check_sidecar.py'
[IO.File]::WriteAllText($sidecarChecker, @'
import re, struct, sys, base64, zlib
# args: xmp  op:offset:fmt:expected ...
# params attr is hex, or 'gz' + 2-digit factor + base64(zlib) when compressed (exif.cc)
s = open(sys.argv[1], encoding='utf-8').read()
items = {}
for m in re.finditer(r'<rdf:li\b[^>]*>', s):
    t = m.group(0)
    if 'darktable:operation="' not in t: continue
    g = lambda n: (re.search(r'darktable:%s="([^"]*)"' % n, t) or [None, None])[1]
    items[g('operation')] = g('params') or ''
def decode(p):
    if p.startswith('gz'):
        return zlib.decompress(base64.b64decode(p[4:]))
    return bytes.fromhex(p)
problems = []
for spec in sys.argv[2:]:
    op, off, fmt, exp = spec.split(':')
    off = int(off); exp = float(exp)
    p = items.get(op)
    if p is None: problems.append('%s missing' % op); continue
    raw = decode(p)
    if fmt == 'u16': val = struct.unpack_from('<H', raw, off)[0]
    elif fmt == 'i32': val = struct.unpack_from('<i', raw, off)[0]
    elif fmt == 'f32': val = struct.unpack_from('<f', raw, off)[0]
    else: problems.append('bad fmt ' + fmt); continue
    if abs(val - exp) > 1e-4: problems.append('%s @%d = %r, expected %r' % (op, off, val, exp))
if problems:
    print('FAIL: ' + '; '.join(problems)); sys.exit(1)
print('PASS: ' + ', '.join(sys.argv[2:]))
'@, (New-Object Text.UTF8Encoding $false))
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
function Check-Sidecar([string]$Xmp, [string[]]$Specs) {
    $out = & $python -B $sidecarChecker $Xmp @Specs 2>&1 | ForEach-Object { "$_" }
    Write-Log ($out -join ' ')
    if ($LASTEXITCODE -ne 0) { throw "sidecar check failed: $Xmp $($Specs -join ' ')" }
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
        $m = (Invoke-Adb @('-s', $id, 'shell', 'getprop', 'ro.product.model')) -join ''
        if ($m.Trim() -eq $Model) { $script:device = $id; break }
    }
    if ($script:device) { break }
    if ($waited -ge $WaitSeconds) { throw "Fairphone not found within ${WaitSeconds}s" }
    Start-Sleep -Seconds 3; $waited += 3
}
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
$folderText = Ui-Text $light "//node[@text and starts-with(@text,'Folder: ')]"
if ($folderText -eq $null) { throw 'no Folder header' }
$folder = "/sdcard/" + ($folderText -replace '^Folder: ', '')
Write-Log "app folder: $folder"
foreach ($p in @($Cr2, $Cr3)) {
    if ((Invoke-Phone @('shell', "ls $folder")) -notcontains "$p.xmp") { throw "$p.xmp not in $folder" }
    Invoke-Phone @('pull', "$folder/$p.xmp", (Join-Path $run "$p.xmp.bak")) | Out-Null
    Write-Log "backed up $p.xmp"
}

try {
    # ================= CR2 =================
    $dark = Open-Darkroom $Cr2
    $panel = Select-Active-Group (Open-Modules-Panel $dark)
    $all = Panel-Texts $panel
    $expected = @('Output color profile', 'Sigmoid', 'Color calibration', 'Input color profile', 'Exposure', 'Orientation', 'Demosaic', 'Highlight reconstruction', 'White balance', 'Raw black/white point')
    $present = @($expected | Where-Object { $all.texts -contains $_ })
    Write-Log "active-modules cards: $($present -join ', ')"
    Check (($present.Count -eq $expected.Count) -and (($present -join '|') -eq ($expected -join '|'))) 'active modules order (last pipe module on top)'
    foreach ($t in @('Raw black/white point', 'Demosaic', 'Input color profile', 'Output color profile')) {
        Check (($all.descs -notcontains "Switch $t on or off")) "no power switch on always-on card '$t'"
    }
    Check (($all.descs -contains 'Switch Exposure on or off')) 'a switchable card (Exposure) does have a power switch'

    # ---- rawprepare ----
    $card = Tap-Row $panel "//node[@text and starts-with(@text,'Raw black/white point')]" 'Raw black/white point' "//node[@text and starts-with(@text,'Black level 0: ')]"
    $card = Find-Scroll $card "//node[@text and starts-with(@text,'White point: ')]" 12
    $texts2 = Ui-Texts $card
    foreach ($f in @('Black level 0: ', 'Black level 1: ', 'Black level 2: ', 'Black level 3: ', 'White point: ')) {
        Check (@($texts2 | Where-Object { $_.StartsWith($f) }).Count -gt 0) "rawprepare shows '$f'"
    }
    Write-Log "flat field shown: $(@($texts2 | Where-Object { $_ -eq 'Flat field correction' }).Count -gt 0)"
    $v0 = Value-Text $card 'Black level 0: '
    Write-Log "Black level 0 before: '$v0'"
    $sc = Find-Scroller-Near $card "//node[@text and starts-with(@text,'Black level 0: ')]"
    Check ($sc -ne $null) 'rawprepare black level 0 has a scroller'
    Drag-Scroller $sc 0.2
    $card = Find-Scroll (Dump-Ui 'rp-after-drag') "//node[@text and starts-with(@text,'Black level 0: ')]" 12
    $v1 = Value-Text $card 'Black level 0: '
    Write-Log "Black level 0 after drag: '$v1'"
    Check ($v1 -ne $null -and $v1 -ne $v0) 'scroller drag changed Black level 0'
    $c = Bounds-Center $sc
    DoubleTap $c[0] $c[1]
    $card = Find-Scroll (Dump-Ui 'rp-after-reset') "//node[@text and starts-with(@text,'Black level 0: ')]" 12
    $v2 = Value-Text $card 'Black level 0: '
    Write-Log "Black level 0 after double-tap reset: '$v2' (neutral is 0)"
    Check ($v2 -eq 'Black level 0: 0') 'double-tap reset the scroller to the field neutral'

    # ---- demosaic ----
    $card = Tap-Row $panel "//node[@text and starts-with(@text,'Demosaic')]" 'Demosaic' "//node[@text='Method']"
    $menu = Open-Choice $card 'Method' 'RCD'
    $menuTexts = Ui-Texts $menu
    Write-Log "method menu: $($menuTexts -join ', ')"
    Check (($menuTexts -contains 'PPG') -and ($menuTexts -contains 'AMaZE') -and ($menuTexts -contains 'VNG4') -and ($menuTexts -contains 'LMMSE')) 'Bayer method entries present'
    Check (($menuTexts -notcontains 'Markesteijn 3-pass') -and ($menuTexts -notcontains 'VNG')) 'X-Trans methods hidden on a Bayer RAW'
    Tap-Menu-Item $menu 'AMaZE' $null
    Start-Sleep -Seconds 6
    $card = Find-Scroll (Dump-Ui 'dm-after') "//node[@text='AMaZE']" 12
    Check (Ui-Has $card "//node[@text='AMaZE']") 'method switched to AMaZE'
    # capture sharpen: plain toggle row (clickable view at the right of the 'Capture sharpen' label)
    $cs = Find-Scroll $card "//node[@text='Capture sharpen']" 12
    $ly = Ui-Y $cs "//node[@text='Capture sharpen']"
    $cy = [int](($ly[0] + $ly[1]) / 2)
    Write-Log "toggle Capture sharpen at 966,$cy"
    Tap 966 $cy
    Start-Sleep -Seconds 3
    $radiusXp = "//node[@text and contains(@text,'adius')]"
    $cs2 = Find-Scroll (Dump-Ui 'cs-on') $radiusXp 12
    Check (Ui-Has $cs2 $radiusXp) 'capture sharpen shows a Radius slider after enabling'
    $sc2 = Find-Scroller-Near $cs2 $radiusXp
    if ($sc2 -ne $null) { Drag-Scroller $sc2 0.7; Write-Log 'radius scroller dragged' }

    # ---- colorin ----
    $card = Tap-Row $panel "//node[@text and starts-with(@text,'Input color profile')]" 'Input color profile' "//node[@text='Input profile']"
    $ci = Find-Scroll $card "//node[@text='Input profile']" 12
    $menu = Open-Choice $ci 'Input profile' ''
    $menuTexts = Ui-Texts $menu
    Write-Log "input profile menu: $($menuTexts -join ', ')"
    # this camera (Canon EOS R6) has no enhanced matrix, so the image-specific entry is 'standard color matrix'
    Check (($menuTexts -contains 'standard color matrix') -and ($menuTexts -contains 'sRGB')) 'camera matrix + built-in input profiles listed'
    Tap-Menu-Item $menu 'sRGB' $null   # DT_COLORSPACE_SRGB = 1, a real change from the current standard matrix (11)
    Start-Sleep -Seconds 5
    # card is already expanded; scroll straight to the rows (re-tapping the header would collapse it)
    $card = Find-Scroll (Dump-Ui 'ci2') "//node[@text='Working profile']" 12
    $menu = Open-Choice $card 'Working profile' ''
    Tap-Menu-Item $menu 'linear Rec709 RGB' $null
    Start-Sleep -Seconds 5
    $card = Find-Scroll (Dump-Ui 'ci3') "//node[@text='Gamut clipping']" 12
    $menu = Open-Choice $card 'Gamut clipping' ''
    Tap-Menu-Item $menu 'sRGB' $null
    Start-Sleep -Seconds 5

    # ---- colorout ----
    $card = Tap-Row $panel "//node[@text and starts-with(@text,'Output color profile')]" 'Output color profile' "//node[@text='Export profile']"
    $menu = Open-Choice $card 'Export profile' ''
    $menuTexts = Ui-Texts $menu
    Check ($menuTexts -contains 'Adobe RGB (compatible)') 'export profile menu has Adobe RGB'
    Tap-Menu-Item $menu 'Adobe RGB (compatible)' $null
    Start-Sleep -Seconds 5

    # ---- save ----
    Tap-XPath (Dump-Ui 'before-save') "//node[@content-desc='Save XMP']" 'Save XMP'
    Wait-Status 'saved' 90 | Out-Null
    Check $true 'sidecar saved and verified (status message)'
    $xmpCr2 = Join-Path $run "$Cr2.xmp.saved"
    Invoke-Phone @('pull', "$folder/$Cr2.xmp", $xmpCr2) | Out-Null
    Check-Sidecar $xmpCr2 @('demosaic:12:i32:1', 'colorin:0:i32:1', 'colorout:0:i32:2', 'rawprepare:16:u16:0')

    # ---- export as JPEG; the color profile comes from the Output color profile card set above (Adobe RGB) ----
    $lt = Back-To-Lighttable
    $tile = Find-Tile $Cr2
    if ($tile -eq $null) { throw "tile $Cr2 not found for export" }
    $c = Ui-Center $tile "//node[@text='$Cr2' or @content-desc='$Cr2']"
    Invoke-Phone @('shell', "input swipe $($c[0]) $($c[1]) $($c[0]) $($c[1]) 800") | Out-Null
    Start-Sleep -Seconds 2
    $menu = Dump-Ui 'tile-menu'
    Tap-XPath $menu "//node[starts-with(@text,'Export')]" 'Export menu item'
    $dlg = Wait-XPath "//node[starts-with(@text,'Export $Cr2')]" 30 'export dialog'
    # the dialog has no profile picker; format defaults to JPEG, output goes to <folder>/darktable_exported
    Tap-XPath (Dump-Ui 'export-confirm') "//node[@text='Export']" 'Export confirm'
    # wait until the export job finished: the status line shows 'Exporting ...' while it runs, so poll the output folder
    $baseName = $Cr2 -replace '\.[^.]+$', ''
    $base = [regex]::Escape($baseName)
    $jpg = @()
    $deadline = [DateTime]::UtcNow.AddSeconds(180)
    while ([DateTime]::UtcNow -lt $deadline) {
        $files = @(Invoke-Phone @('shell', "ls $folder/darktable_exported 2>/dev/null || true"))
        $jpg = @($files | Where-Object { $_ -match ($base + '(\.[^.]+)?\.jpe?g$') })
        if ($jpg.Count -gt 0) { break }
        Start-Sleep -Seconds 3
    }
    Write-Log "exported files: $($jpg -join ', ')"
    Check ($jpg.Count -gt 0) 'Adobe RGB export produced a file in darktable_exported'
    foreach ($j in $jpg) { Invoke-Phone @('shell', "rm -f '$folder/darktable_exported/$j'") | Out-Null }

    # ================= CR3 =================
    $dark = Open-Darkroom $Cr3
    $panel = Select-Active-Group (Open-Modules-Panel $dark)
    $all3 = Panel-Texts $panel
    foreach ($t in @('Raw black/white point', 'Demosaic', 'Input color profile', 'Output color profile')) {
        Check (($all3.texts -contains $t) -and ($all3.descs -notcontains "Switch $t on or off")) "CR3: always-on card '$t' present without power switch"
    }
    $card = Tap-Row $panel "//node[@text and starts-with(@text,'Demosaic')]" 'Demosaic (CR3)' "//node[@text='Method']"
    $menu = Open-Choice $card 'Method' ''
    $menuTexts = Ui-Texts $menu
    Check (($menuTexts -notcontains 'Markesteijn 3-pass') -and ($menuTexts -contains 'RCD')) 'CR3 method list is Bayer (no X-Trans entries)'
    Tap-Menu-Item $menu 'PPG' $null
    Start-Sleep -Seconds 6
    Tap-XPath (Dump-Ui 'cr3-save') "//node[@content-desc='Save XMP']" 'Save XMP (CR3)'
    Wait-Status 'saved' 90 | Out-Null
    $xmpCr3 = Join-Path $run "$Cr3.xmp.saved"
    Invoke-Phone @('pull', "$folder/$Cr3.xmp", $xmpCr3) | Out-Null
    Check-Sidecar $xmpCr3 @('demosaic:12:i32:0')
} finally {
    # restore the original sidecars
    foreach ($p in @($Cr2, $Cr3)) {
        $bak = Join-Path $run "$p.xmp.bak"
        if (Test-Path -LiteralPath $bak) { Invoke-Phone @('push', $bak, "$folder/$p.xmp") | Out-Null }
    }
    $crashes = @(Invoke-Phone @('logcat', '-d') | Where-Object { $_ -match 'FATAL EXCEPTION' -and $_ -match $package })
    if ($crashes.Count -gt 0) { Write-Log "CRASHES: $($crashes -join '; ')" } else { Write-Log 'no FATAL EXCEPTION in logcat' }
    $log | Set-Content (Join-Path $run 'result.txt') -Encoding UTF8
}
if ($crashes.Count -gt 0) { throw 'crashes in logcat' }
Write-Log "ALL PASS - evidence in $run"
