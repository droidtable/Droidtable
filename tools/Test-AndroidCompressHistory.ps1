param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string]$FixtureId = 'canon-cr2-masks-7894',
    [int]$MaxDimension = 512,
    [double]$ExposureDelta = 0.5,
    [int]$TimeoutMinutes = 25,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Step 5 device check for the history panel's "compress history stack" button (darktable desktop's
# compress): EngineDebugActivity opens the fixture, EditSession.compress() makes the compressed stack
# the pending baseline, and `save` publishes it through the real Binder path (engine stages the
# compressed baseline, SidecarStore validates with the adopted native hash, backs up, publishes,
# verifies). Jobs on a private copy of the fixture XMP, in one engine process:
#   1 plain render | 2 compress + save | 3 compress again + save (idempotent no-op)
#   4 render the saved (compressed) XMP | 5 compress + an exposure edit + save (second copy)
# Checks: the renders succeed; the save publishes and changes the XMP without a leftover backup and with
# the RAW untouched; the second compress is a no-op that writes nothing; the independent Python probe
# accepts the saved XMP as exactly darktable's compression of the original; the compress+edit save is
# accepted as compressed + one exposure edit; the reload render equals the plain render (compression must
# not change the image); desktop darktable renders the original and the saved XMP alike; the original
# fixture files are unchanged.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
$run = Join-Path $local ('android-compress\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
$work = 'compress-work.xmp'; $work2 = 'compress-work2.xmp'
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('shell', "rm -f $remote/render-*.png $remote/$work $remote/$work2 $remote/$work.droidtable-bak-* $remote/$work2.droidtable-bak-*") | Out-Null
$sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw 2>/dev/null; true")) -join ' '
if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
Invoke-Adb @('push', $xmpLocal, "$remote/$work") | Out-Null
Invoke-Adb @('push', $xmpLocal, "$remote/$work2") | Out-Null

$delta = $ExposureDelta.ToString([Globalization.CultureInfo]::InvariantCulture)
$jobs = @(
    "plain|$raw|$work|$MaxDimension",
    "compress-save|$raw|$work|$MaxDimension|compress,save",
    "compress-noop|$raw|$work|$MaxDimension|compress,save",
    "reload|$raw|$work|$MaxDimension",
    "compress-edit-save|$raw|$work2|$MaxDimension|compress,exposure=$delta,save"
) -join ';'
Invoke-Adb @('shell', "am force-stop $package") | Out-Null
# Heavy fixtures log a lot; keep the first job lines from rotating out of the ring buffer.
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

function Get-Line([int]$N) { @($log -split "`n" | Where-Object { $_ -match "#$N case=" }) -join "`n" }
$checks = [ordered]@{}
foreach ($n in 1, 4) { $checks["job$n render"] = (Get-Line $n) -match 'outcome=success' }
$compressLine = Get-Line 2; $noopLine = Get-Line 3; $editLine = Get-Line 5
$checks.compressApplied = ($compressLine -match 'compressOutcome=true') -and ($compressLine -match 'compressed=true')
$checks.stackShrank = [bool]($compressLine -match 'savedSteps=(\d+).*savedEnd=(\d+).*openedEnd=(\d+)') -and
    ([int]$Matches[1] -lt [int]$Matches[3]) -and ([int]$Matches[2] -eq [int]$Matches[1])
$checks.savePublished = $compressLine -match 'save=PUBLISHED published=true'
$checks.saveChangedXmp = $compressLine -match 'xmpChanged=true'
$checks.saveLeftNoBackup = $compressLine -match 'backupsLeft=0'
$checks.rawUnchanged = $log -notmatch 'rawUnchanged=false'
$checks.secondCompressIsNoop = ($noopLine -match 'compressOutcome=false') -and ($noopLine -match 'save=NO_CHANGES') -and ($noopLine -match 'xmpChanged=false')
$checks.compressEditSavePublished = ($editLine -match 'compressOutcome=true') -and ($editLine -match 'save=PUBLISHED published=true') -and ($editLine -match 'xmpChanged=true')

$pulled = Join-Path $run 'saved.xmp'
Invoke-Adb @('pull', "$remote/$work", $pulled) | Out-Null
$pulledEdit = Join-Path $run 'saved-edit.xmp'
Invoke-Adb @('pull', "$remote/$work2", $pulledEdit) | Out-Null
foreach ($n in 1, 4) { Invoke-Adb @('pull', "$remote/render-$n.png", (Join-Path $run "render-$n.png")) | Out-Null }
$remoteBackups = (Invoke-Adb @('shell', "ls $remote 2>/dev/null | grep -e $work.droidtable-bak -e $work2.droidtable-bak; true")) -join ''
$checks.noBackupFilesRemain = [string]::IsNullOrWhiteSpace($remoteBackups)

# Independent probe: the saved XMP must be exactly darktable's compression of the original sidecar.
& $python -B (Join-Path $PSScriptRoot 'check_compress_history.py') $xmpLocal $pulled
$checks.compressProbeAcceptsSavedXmp = ($LASTEXITCODE -eq 0)

# The compress+edit save must be the compressed sidecar plus exactly one exposure edit.
$probe = Join-Path $run 'edit-params.bin'
& $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $pulled exposure $probe --priority 0 | Out-Null
& $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $pulled $pulledEdit --edit-operation exposure --edit-params $probe --instance-priority 0 | Out-Null
$checks.oracleAcceptsCompressPlusEdit = ($LASTEXITCODE -eq 0)

$compare = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
$reloadVsPlain = & $compare -First (Join-Path $run 'render-1.png') -Second (Join-Path $run 'render-4.png')
$checks.reloadEqualsPlain = ($reloadVsPlain.changedSamples -eq 0) -or ($reloadVsPlain.maxAbsoluteError16Bit -le 256)

# Desktop darktable renders the original and the phone-compressed XMP alike (compression must not
# change the image; same machine and thread count, so this should be exact).
$tolerance = (Get-Content (Join-Path $root 'compatibility\comparison-policy.json') -Raw | ConvertFrom-Json).androidComparison.acceptance
$compressedFixture = $case | ConvertTo-Json -Depth 10 | ConvertFrom-Json
$compressedFixture.xmpPath = $pulled.Substring($local.Length + 1)
$compressedFixture.xmpSha256 = Get-Sha256 $pulled
$compressedInventory = Join-Path $run 'compressed-fixture.json'
@{ cases = @($compressedFixture) } | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $compressedInventory -Encoding UTF8
$oldThreads = $env:OMP_NUM_THREADS; $oldPath = $env:PATH
try {
    if (@('canon-cr2-masks-7894', 'canon-cr2-masks-8136') -contains $FixtureId) { $env:OMP_NUM_THREADS = '1' } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
    $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
    $cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
    $desktopOriginal = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli $cli -FixtureId $FixtureId -MaxDimension $MaxDimension)[-1]
    $desktopCompressed = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli $cli -InventoryPath $compressedInventory -FixtureId $FixtureId -MaxDimension $MaxDimension)[-1]
} finally { if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }; $env:PATH = $oldPath }
$desktopMetrics = & $compare -First (Join-Path $desktopOriginal 'render-1\reference.png') -Second (Join-Path $desktopCompressed 'render-1\reference.png')
$violations = @()
if ($desktopMetrics.meanAbsoluteError16Bit -gt $tolerance.meanAbsoluteError16Bit) { $violations += 'mean' }
if ($desktopMetrics.rootMeanSquareError16Bit -gt $tolerance.rootMeanSquareError16Bit) { $violations += 'rmse' }
if ($desktopMetrics.samplesAbove256 / $desktopMetrics.sampleCount -gt $tolerance.maxSamplesAbove256Fraction) { $violations += '>256' }
if ($desktopMetrics.samplesAbove1024 / $desktopMetrics.sampleCount -gt $tolerance.maxSamplesAbove1024Fraction) { $violations += '>1024' }
$checks.desktopRendersOriginalAndCompressedAlike = $violations.Count -eq 0
$checks.originalFixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256) -and ((Get-Sha256 $xmpLocal) -eq $case.xmpSha256)

[ordered]@{
    fixture = $FixtureId; checks = $checks
    reloadVsPlain = $reloadVsPlain; desktopOriginalVsCompressed = $desktopMetrics
    jobLines = @(1..5 | ForEach-Object { Get-Line $_ })
} | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
$checks.GetEnumerator() | ForEach-Object { Write-Host ("{0,-34} {1}" -f $_.Key, $(if ($_.Value) { 'PASS' } else { 'FAIL' })) }
Write-Host "Results: $run"
if (@($checks.Values | Where-Object { -not $_ }).Count) { throw 'At least one compress-history device check failed' }
