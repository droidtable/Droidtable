param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-sample1',
    [int]$MaxDimension = 512,
    [double]$ExposureDelta = 0.5,
    [int]$TimeoutMinutes = 15,
    [switch]$Install
)

# Step 5 precondition on the device: a RAW without sidecar. The RAW is copied alone into a folder of the app's external
# files directory (nosc\<raw name>, so xmpMM:DerivedFrom matches the desktop's) and four jobs run in one engine process:
#   1 render with no sidecar | 2 render with an exposure edit | 3 save (creates the first sidecar) | 4 render the created XMP
# Compared with desktop darktable on the same RAW: the default render (Android tolerance), the created sidecar (the
# independent oracle: desktop default + one exposure edit, import_timestamp aside) and the desktop reload of the created
# sidecar against the phone's edit preview (Android tolerance). Run tools\Test-HostNoSidecar.ps1 first: its desktop
# default sidecar and exposure params are the reference.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$tolerance = (Get-Content (Join-Path $root 'compatibility\comparison-policy.json') -Raw | ConvertFrom-Json).androidComparison.acceptance
$run = Join-Path $local ('android-no-sidecar\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}
function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }
function Test-Tolerance($m) {
    -not ($m.meanAbsoluteError16Bit -gt $tolerance.meanAbsoluteError16Bit -or $m.rootMeanSquareError16Bit -gt $tolerance.rootMeanSquareError16Bit -or
        ($m.samplesAbove256 / $m.sampleCount) -gt $tolerance.maxSamplesAbove256Fraction -or
        ($m.samplesAbove1024 / $m.sampleCount) -gt $tolerance.maxSamplesAbove1024Fraction)
}

$hostRun = Get-ChildItem (Join-Path $local 'host-no-sidecar') -Directory | Where-Object { Test-Path (Join-Path $_.FullName "$FixtureId\desktop-normalized.xmp") } | Sort-Object Name | Select-Object -Last 1
if (-not $hostRun) { throw 'Run tools\Test-HostNoSidecar.ps1 first (desktop reference sidecar and params)' }
$desktopDefault = Join-Path $hostRun.FullName "$FixtureId\desktop-normalized.xmp"
$paramsFile = Join-Path $hostRun.FullName "$FixtureId\exposure.bin"
$desktopRender = Join-Path $hostRun.FullName "$FixtureId\desktop-default\render.png"

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }

$rawLocal = Join-Path $local $case.rawPath
if ((Get-Sha256 $rawLocal) -ne $case.rawSha256) { throw 'Fixture does not match fixtures.json' }
$raw = Split-Path -Leaf $case.rawPath
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
# the RAW alone in its own folder, under its real name
# the nosc dir is made by the adb shell user; 2777 (setgid like the files root) lets the app traverse it and
# makes app-created files (the new sidecar) group ext_data_rw, so the adb shell can pull them back
Invoke-Adb @('shell', "rm -rf $remote/nosc; mkdir -p $remote/nosc; chmod 2777 $remote/nosc; rm -f $remote/render-*.png") | Out-Null
# pushed, not copied on the device: files made by the adb shell user are not readable by the app
Invoke-Adb @('push', $rawLocal, "$remote/nosc/$raw") | Out-Null

$delta = $ExposureDelta.ToString([Globalization.CultureInfo]::InvariantCulture)
$xmp = "nosc/$raw.xmp"; $rawRel = "nosc/$raw"
$jobs = @(
    "default|$rawRel|$xmp|$MaxDimension",
    "edit-preview|$rawRel|$xmp|$MaxDimension|exposure=$delta",
    "save|$rawRel|$xmp|$MaxDimension|exposure=$delta,save",
    "reload|$rawRel|$xmp|$MaxDimension"
) -join ';'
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
function Get-Line([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" })[0] }

$checks = [ordered]@{}
foreach ($n in 1, 2, 4) { $checks["job$n"] = (Get-Line $n) -match 'outcome=success' }
if (-not ($checks.job1 -and $checks.job2 -and $checks.job4)) { 1..4 | ForEach-Object { Write-Host (Get-Line $_) }; throw 'A render job failed; see logcat.txt' }
$saveLine = Get-Line 3
$checks.firstSidecarCreated = ($saveLine -match 'save=PUBLISHED published=true') -and ($saveLine -match 'xmpExists=true')
$checks.noBackupAndNoRawChange = ($saveLine -match 'backupsLeft=0') -and ($log -notmatch 'rawUnchanged=false')
$listing = @((Invoke-Adb @('shell', "ls $remote/nosc")) | Where-Object { $_ })
$checks.onlyRawAndSidecarInFolder = (@($listing | Sort-Object) -join '|') -eq (@($raw, "$raw.xmp" | Sort-Object) -join '|')

$pulled = Join-Path $run 'created.xmp'
Invoke-Adb @('pull', "$remote/$xmp", $pulled) | Out-Null
foreach ($n in 1, 2, 4) { Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null }
$text = [IO.File]::ReadAllText($pulled)
[IO.File]::WriteAllText((Join-Path $run 'created-normalized.xmp'), [regex]::Replace($text, 'darktable:import_timestamp="[^"]*"', 'darktable:import_timestamp="0"'), (New-Object Text.UTF8Encoding $false))
& $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $desktopDefault (Join-Path $run 'created-normalized.xmp') --edit-operation exposure --edit-params $paramsFile --instance-priority 0 | Out-Null
$checks.createdSidecarIsDesktopDefaultPlusOneEdit = ($LASTEXITCODE -eq 0)

$compare = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
$defaultVsDesktop = & $compare -First $desktopRender -Second (Join-Path $run 'render-1.png')
$checks.defaultRenderMatchesDesktop = Test-Tolerance $defaultVsDesktop
$editVsDefault = & $compare -First (Join-Path $run 'render-1.png') -Second (Join-Path $run 'render-2.png')
$checks.editChangesPixels = $editVsDefault.changedSamples -gt 0
$reloadVsPreview = & $compare -First (Join-Path $run 'render-2.png') -Second (Join-Path $run 'render-4.png')
$checks.phoneReloadEqualsEditPreview = ($reloadVsPreview.changedSamples -eq 0) -or ($reloadVsPreview.maxAbsoluteError16Bit -le 256)

# desktop reload of the sidecar the phone created
$editedFixture = $case | ConvertTo-Json -Depth 10 | ConvertFrom-Json
$editedFixture.xmpPath = $pulled.Substring($local.Length + 1)
$editedFixture.xmpSha256 = Get-Sha256 $pulled
$editedInventory = Join-Path $run 'edited-fixture.json'
@{ cases = @($editedFixture) } | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $editedInventory -Encoding UTF8
$oldThreads = $env:OMP_NUM_THREADS; $oldPath = $env:PATH
try {
    if (@('canon-cr2-masks-7894', 'canon-cr2-masks-8136') -contains $FixtureId) { $env:OMP_NUM_THREADS = '1' } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
    $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
    $desktop = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') `
        -InventoryPath $editedInventory -FixtureId $FixtureId -MaxDimension $MaxDimension)[-1]
} finally { if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }; $env:PATH = $oldPath }
$desktopReload = & $compare -First (Join-Path $desktop 'render-1\reference.png') -Second (Join-Path $run 'render-2.png')
$checks.desktopReloadMatchesPhonePreview = Test-Tolerance $desktopReload
$checks.originalFixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256) -and ((Get-Sha256 (Join-Path $local $case.xmpPath)) -eq $case.xmpSha256)

[ordered]@{
    fixture = $FixtureId; hostReference = $hostRun.FullName; checks = $checks
    defaultVsDesktop = $defaultVsDesktop; editVsDefault = $editVsDefault; phoneReloadVsPreview = $reloadVsPreview; desktopReloadVsPhonePreview = $desktopReload
    jobLines = @(1..4 | ForEach-Object { Get-Line $_ })
} | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
$checks.GetEnumerator() | ForEach-Object { Write-Host ("{0,-42} {1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' })) }
Write-Host "Results: $run"
if (@($checks.Values | Where-Object { -not $_ }).Count) { throw 'At least one no-sidecar device check failed' }
