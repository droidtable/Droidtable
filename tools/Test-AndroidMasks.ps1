param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-masks-7894',
    [int]$MaxDimension = 512,
    [int]$TimeoutMinutes = 15,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install,
    # the drawn shape: a circle, or (Roadmap_mask.md M3b) the app's 6-corner path / L-shaped brush stroke, the
    # MaskCurves output also used by Test-HostMaskGeometry.ps1 (see MaskCurvesTest); 'parametric' (M4) is a
    # blend-only edit: CONDITIONAL mode + a blendif bit + a sculpted ramp, no forms.tlv; 'blend' is a blend-mode
    # edit (the blending box: multiply on exposure prio 1, blend only, no forms.tlv)
    [ValidateSet('circle', 'path', 'brush', 'parametric', 'blend')]
    [string]$Shape = 'circle'
)

# Mask device check (Roadmap_mask.md M3): through the real Binder path (EngineDebugActivity ->
# EngineClient -> :engine process -> JNI -> dd_host_set_module_mask / dd_host_write_sidecar), on a
# private copy of a mask fixture's XMP, in one engine process:
#   1 plain render | 2 render with a drawn circle (-Shape: or the app's path / brush stroke) mask on exposure prio 1 | 3 a refused mask edit on
#     flip (not blending-capable) saved as a no-op | 4 save the mask edit | 5 render the saved XMP |
#   6 the drawn-mask geometry of the original XMP (dd_host_mask_geometry through Binder + JNI) |
#   7 graduatednd's module-frame geometry of the same XMP (dd_host_module_geometry, protocol 12)
# Checks: the mask edit changes pixels; the save publishes a verified XMP that the independent Python
# oracle accepts as "original + one mask edit" (blend + masks TLV); the refusal wrote nothing; the
# reload renders like the edit preview; desktop darktable reloading the saved XMP matches the phone's
# edit preview within the Android tolerance policy; no backup is left; the RAW and the original fixture
# files are unchanged.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-masks\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}

function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }

$rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
if ((Get-Sha256 $rawLocal) -ne $case.rawSha256 -or (Get-Sha256 $xmpLocal) -ne $case.xmpSha256) { throw 'Fixture does not match fixtures.json' }
$raw = Split-Path -Leaf $case.rawPath
$work = 'mask-work.xmp'
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/render-*.png $remote/$work $remote/$work.droidtable-bak-* $remote/edit1.blend.bin $remote/edit1.forms.tlv") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
Invoke-Adb @('push', $xmpLocal, "$remote/$work") | Out-Null

# The mask edit to apply: a circle unioned into exposure prio 1's existing drawn group, built by the
# same prepare_mask_edit.py the host proof (Test-HostMasks.ps1) uses.
$prefix = Join-Path $run 'edit1'
[void](New-Item -ItemType Directory -Path $prefix)
$specPath = Join-Path $prefix 'spec.json'
# later group children combine like the app's MaskEditor.defaultChildState: UNION, a brush stroke SUM (3 | 128)
$spec = switch ($Shape) {
    'path' { '{"action":"draw","shape":{"kind":"path","formid":1792600001,"name":"path 9","points":[[0.25,0.300000012,0.211666659,0.346666694,0.288333327,0.25333336,0.003,0.003,1],[0.449999988,0.219999999,0.388333321,0.211666644,0.511666596,0.228333339,0.006,0.006,1],[0.620000005,0.349999994,0.595000029,0.286666662,0.644999981,0.413333327,0.003,0.003,1],[0.600000024,0.600000024,0.600000024,0.600000024,0.600000024,0.600000024,0.006,0.006,2],[0.400000006,0.680000007,0.463333338,0.696666658,0.336666673,0.663333356,0.003,0.003,1],[0.219999999,0.5,0.24499999,0.563333333,0.194999993,0.436666638,0.006,0.006,1]],"union":true}}' }
    'brush' { '{"action":"draw","shape":{"kind":"brush","formid":1792600001,"name":"brush 9","points":[[0.300000001,0.35,0.2333333462,0.35,0.366666672,0.35,0.05,0.05,1.0,0.66,1],[0.499999982,0.35,0.466666651,0.316666669,0.533333343,0.383333361,0.052,0.052,1.0,0.66,1],[0.500000012,0.549999988,0.500000012,0.483333266,0.500000042,0.616666651,0.051,0.051,1.0,0.66,1]],"state":131}}' }
    # M4: parametric edit on exposure prio 1 — the fixture already has CONDITIONAL with blendif bit 1
    # (GRAY_in in its RGB_SCENE colorspace) and the default full ramp; sculpt that active channel's
    # ramp (blend offsets 68..80 = channel 0, slots 0..3) to 0, 0, 0.6, 0.9 so the mask visibly changes;
    # the drawn forms stay unchanged, so no forms.tlv is written
    'parametric' { '{"action":"parametric","bit":1,"set_blend_float":[[76,0.6],[80,0.9]]}' }
    # the blending box: exposure prio 1 blended in multiply (scene-referred RGB) inside its existing mask
    'blend' { '{"action":"blend","mode":4}' }
    default { '{"action":"draw","shape":{"kind":"circle","formid":1792600001,"name":"circle 9","points":[[0.5,0.5,0.2,0.01]],"union":true}}' }
}
[IO.File]::WriteAllText($specPath, $spec, (New-Object Text.UTF8Encoding($false)))
$editJson = & $python -B (Join-Path $PSScriptRoot 'prepare_mask_edit.py') $xmpLocal exposure 1 $prefix --spec $specPath
if ($LASTEXITCODE -ne 0) { throw "prepare_mask_edit failed: $editJson" }
$edit = $editJson | ConvertFrom-Json
Invoke-Adb @('push', $edit.blend, "$remote/edit1.blend.bin") | Out-Null
if ($edit.forms) { Invoke-Adb @('push', $edit.forms, "$remote/edit1.forms.tlv") | Out-Null } else { Invoke-Adb @('shell', "rm -f $remote/edit1.forms.tlv") | Out-Null }

$jobs = @(
    "plain|$raw|$work|$MaxDimension",
    "mask-preview|$raw|$work|$MaxDimension|mask=edit1,maskop=exposure,maskprio=1",
    "reject-flip|$raw|$work|$MaxDimension|mask=edit1,maskop=flip,maskprio=0,save",
    "mask-save|$raw|$work|$MaxDimension|mask=edit1,maskop=exposure,maskprio=1,save",
    "reload|$raw|$work|$MaxDimension",
    "geometry|$raw|geometry.xmp|$MaxDimension|geometry",
    "module-geometry|$raw|geometry.xmp|$MaxDimension|geometry,geomop=graduatednd:0",
    # protocol 16: the blendif channel view ('c' over a ramp slider) — DISPLAY_CHANNEL|DISPLAY_L = 10
    "mask-channel|$raw|$work|$MaxDimension|mask=edit1,maskop=exposure,maskprio=1,maskdisplay=10"
) -join ';'
Invoke-Adb @('push', $xmpLocal, "$remote/geometry.xmp") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/geometry-6.txt $remote/geometry-7.txt") | Out-Null

Invoke-Adb @('shell', "am force-stop $package") | Out-Null
Invoke-Adb @('logcat', '-G', '16M') | Out-Null
Invoke-Adb @('logcat', '-c') | Out-Null
Invoke-Adb @('shell', "am start -n $package/droidtable.engine.EngineDebugActivity --es jobs '$jobs'") | Out-Null
$log = ''; $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes)
while ([DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Seconds 3
    $log = (Invoke-Adb @('logcat', '-d', '-s', 'DROIDTABLE_E2E:I', '-s', 'AndroidRuntime:E')) -join "`n"
    if ($log -match 'still alive, done') { break }
    if (Test-AppCrash $log) { break } # crashed app process: do not wait out the timeout
}
Set-Content -LiteralPath (Join-Path $run 'logcat.txt') -Value $log -Encoding UTF8
if ($log -notmatch 'still alive, done') {
    $crash = Test-AppCrash $log
    if ($crash) { throw "The device job crashed: $crash (see logcat.txt)" }
    throw 'The device jobs did not finish in time'
}

# all log lines of job n (the maskOutcome line plus the result/save line)
function Get-Lines([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" }) -join "`n" }
$checks = [ordered]@{}
foreach ($n in 1, 2, 5, 8) { $checks["job${n}RenderOk"] = (Get-Lines $n) -match 'outcome=success' }
$checks.maskPreviewApplied = (Get-Lines 2) -match 'maskOutcome=APPLIED'
$checks.maskPreviewChangedPixels = $false # set below
$checks.channelPreviewApplied = (Get-Lines 8) -match 'maskOutcome=APPLIED'
$checks.channelPreviewChangedPixels = $false # set below
$saveLine = Get-Lines 4; $rejectLine = Get-Lines 3
$checks.flipRefused = ($rejectLine -match 'maskOutcome=NOT_MASKABLE') -and ($rejectLine -match 'save=NO_CHANGES') -and ($rejectLine -match 'xmpChanged=false')
$checks.savePublished = ($saveLine -match 'maskOutcome=APPLIED') -and ($saveLine -match 'save=PUBLISHED published=true') -and ($saveLine -match 'xmpChanged=true')
$checks.saveLeftNoBackup = $saveLine -match 'backupsLeft=0'
$checks.rawUnchanged = $log -notmatch 'rawUnchanged=false'

$pulled = Join-Path $run 'saved.xmp'
Invoke-Adb @('pull', "$remote/$work", $pulled) | Out-Null
foreach ($n in 1, 2, 5, 8) { Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null }
$remoteBackups = (Invoke-Adb @('shell', "ls $remote 2>/dev/null | grep $work.droidtable-bak; true")) -join ''
$checks.noBackupFilesRemain = [string]::IsNullOrWhiteSpace($remoteBackups)

# Independent oracle: the saved XMP must be the original plus exactly one mask edit (blend + forms TLV;
# a parametric-only edit carries the blend only, no masks_tlv).
$oracleSpec = Join-Path $run 'oracle.json'
$oracleEdit = @{
    operation = 'exposure'; priority = 1; params = $edit.params; enabled = $true
    blend = $edit.blend
}
if ($edit.forms) { $oracleEdit.masks_tlv = $edit.forms }
ConvertTo-Json -InputObject @($oracleEdit) | Set-Content -LiteralPath $oracleSpec -Encoding UTF8
& $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $xmpLocal $pulled --edits-json $oracleSpec | Out-Null
$checks.oracleAcceptsSavedXmp = ($LASTEXITCODE -eq 0)

$compare = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
$maskVsPlain = & $compare -First (Join-Path $run 'render-1.png') -Second (Join-Path $run 'render-2.png')
$reloadVsPreview = & $compare -First (Join-Path $run 'render-2.png') -Second (Join-Path $run 'render-5.png')
# the channel view (render-8) must differ from both the plain render and the mask-applied image
$channelVsPlain = & $compare -First (Join-Path $run 'render-1.png') -Second (Join-Path $run 'render-8.png')
$channelVsMaskEdit = & $compare -First (Join-Path $run 'render-2.png') -Second (Join-Path $run 'render-8.png')
$checks.maskPreviewChangedPixels = $maskVsPlain.changedSamples -gt 0
$checks.reloadEqualsEditPreview = ($reloadVsPreview.changedSamples -eq 0) -or ($reloadVsPreview.maxAbsoluteError16Bit -le 256)
$checks.channelPreviewChangedPixels = ($channelVsPlain.changedSamples -gt 0) -and ($channelVsMaskEdit.changedSamples -gt 0)

# Desktop darktable reloads the XMP saved on the phone; its render must match the phone's edit preview
# within the Android tolerance policy (desktop CPU vs ARM differ by libm rounding).
$tolerance = (Get-Content (Join-Path $root 'compatibility\comparison-policy.json') -Raw | ConvertFrom-Json).androidComparison.acceptance
$editedFixture = $case | ConvertTo-Json -Depth 10 | ConvertFrom-Json
$editedFixture.xmpPath = $pulled.Substring($local.Length + 1)
$editedFixture.xmpSha256 = Get-Sha256 $pulled
$editedInventory = Join-Path $run 'edited-fixture.json'
@{ cases = @($editedFixture) } | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $editedInventory -Encoding UTF8
$oldThreads = $env:OMP_NUM_THREADS; $oldPath = $env:PATH
try {
    $env:OMP_NUM_THREADS = '1' # denoiseprofile depends on the thread count
    $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
    $desktop = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') `
        -InventoryPath $editedInventory -FixtureId $FixtureId -MaxDimension $MaxDimension)[-1]
} finally { if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }; $env:PATH = $oldPath }
$desktopMetrics = & $compare -First (Join-Path $desktop 'render-1\reference.png') -Second (Join-Path $run 'render-2.png')
$violations = @()
if ($desktopMetrics.meanAbsoluteError16Bit -gt $tolerance.meanAbsoluteError16Bit) { $violations += 'mean' }
if ($desktopMetrics.rootMeanSquareError16Bit -gt $tolerance.rootMeanSquareError16Bit) { $violations += 'rmse' }
if ($desktopMetrics.samplesAbove256 / $desktopMetrics.sampleCount -gt $tolerance.maxSamplesAbove256Fraction) { $violations += '>256' }
if ($desktopMetrics.samplesAbove1024 / $desktopMetrics.sampleCount -gt $tolerance.maxSamplesAbove1024Fraction) { $violations += '>1024' }
$checks.desktopReloadMatchesPhonePreview = $violations.Count -eq 0
$checks.originalFixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256) -and ((Get-Sha256 $xmpLocal) -eq $case.xmpSha256)

# Drawn-mask geometry through Binder + JNI (dd_host_mask_geometry, protocol 9) on the original fixture XMP: the grid
# round trip and, without other geometric modules, the analytic rawprepare + orientation golden (check_mask_geometry.py).
$geometry = Join-Path $run 'geometry-6.txt'
$checks.geometryAnswered = (Get-Lines 6) -match 'geometry outcome=success'
if ($checks.geometryAnswered) {
    Invoke-Adb @('pull', "$remote/geometry-6.txt", $geometry) | Out-Null
    $geometryReport = @(& $python -B (Join-Path $PSScriptRoot 'check_mask_geometry.py') $geometry --xmp $xmpLocal --raw $rawLocal)
    $checks.geometryMatchesDarktable = $LASTEXITCODE -eq 0
    [IO.File]::WriteAllLines((Join-Path $run 'geometry-check.txt'), [string[]]$geometryReport)
    $geometryReport | ForEach-Object { Write-Host "  $_" }
} else { $checks.geometryMatchesDarktable = $false }

# Module-frame geometry through Binder + JNI (dd_host_module_geometry, protocol 12) for graduatednd on the same XMP:
# the round trip, and with no distorting module after graduatednd the identity map at the preview size
# (check_graduatednd_geometry.py, geometry only).
$moduleGeometry = Join-Path $run 'geometry-7.txt'
$checks.moduleGeometryAnswered = (Get-Lines 7) -match 'geometry outcome=success'
if ($checks.moduleGeometryAnswered) {
    Invoke-Adb @('pull', "$remote/geometry-7.txt", $moduleGeometry) | Out-Null
    $moduleReport = @(& $python -B (Join-Path $PSScriptRoot 'check_graduatednd_geometry.py') $moduleGeometry --expect-identity)
    $checks.moduleGeometryMatchesDarktable = $LASTEXITCODE -eq 0
    [IO.File]::WriteAllLines((Join-Path $run 'module-geometry-check.txt'), [string[]]$moduleReport)
    $moduleReport | ForEach-Object { Write-Host "  $_" }
} else { $checks.moduleGeometryMatchesDarktable = $false }

[ordered]@{
    fixture = $FixtureId; shape = $Shape; checks = $checks
    maskVsPlain = $maskVsPlain; reloadVsEditPreview = $reloadVsPreview; desktopReloadVsPhonePreview = $desktopMetrics; desktopReload = $desktop
    jobLines = @(1..7 | ForEach-Object { Get-Lines $_ })
} | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
$checks.GetEnumerator() | ForEach-Object { Write-Host ("{0,-32} {1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' })) }
Write-Host "Results: $run"
if (@($checks.Values | Where-Object { -not $_ }).Count) { throw 'At least one device mask check failed' }
