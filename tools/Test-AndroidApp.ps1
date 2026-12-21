param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [ValidateSet('preview', 'full')][string[]]$Modes = @('preview', 'full'),
    [int]$PreviewDimension = 512,
    [int]$TimeoutMinutes = 20,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Step 2i: render the private fixtures through the real app path on the device
# (EngineDebugActivity -> EngineClient -> Binder -> :engine process) and compare
# with desktop darktable-cli under the Android tolerance policy. The inputs are
# pushed with adb into the app's external files directory; nothing needs to be
# copied by hand. Records peak engine memory, latency and that the originals
# are unchanged.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$tolerance = (Get-Content (Join-Path $root 'compatibility\comparison-policy.json') -Raw | ConvertFrom-Json).androidComparison.acceptance
$run = Join-Path $local ('android-app\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
# denoiseprofile depends on the thread count: the desktop reference runs single-threaded for these.
$threadDependent = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136')

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) {
    Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null
}
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null

function Get-EnginePeakKiB {
    $text = (Invoke-Adb @('shell', 'for p in $(pidof droidtable.app.debug:engine); do grep VmHWM /proc/$p/status; done')) -join ' '
    if ($text -match 'VmHWM:\s*(\d+)') { [int]$Matches[1] } else { 0 }
}

$results = @()
foreach ($id in $FixtureIds) {
    $case = @($inventory.cases | Where-Object id -eq $id)[0]
    $rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
    $raw = Split-Path -Leaf $case.rawPath; $xmp = Split-Path -Leaf $case.xmpPath
    foreach ($file in @(@($rawLocal, $case.rawSha256), @($xmpLocal, $case.xmpSha256))) {
        $hash = (Get-FileHash -LiteralPath $file[0] -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($hash -ne $file[1]) { throw "Fixture $($file[0]) does not match fixtures.json" }
    }
    $sizes = (Invoke-Adb @('shell', "stat -c '%n %s' $remote/$raw $remote/$xmp 2>/dev/null; true")) -join ' '
    if ($sizes -notmatch [regex]::Escape("$raw $((Get-Item $rawLocal).Length)")) { Invoke-Adb @('push', $rawLocal, "$remote/$raw") | Out-Null }
    Invoke-Adb @('push', $xmpLocal, "$remote/$xmp") | Out-Null

    foreach ($mode in $Modes) {
        $max = if ($mode -eq 'preview') { $PreviewDimension } else { 0 }
        $dir = Join-Path $run "$id-$mode"; [void](New-Item -ItemType Directory -Path $dir)
        Invoke-Adb @('shell', "am force-stop $package") | Out-Null
        Invoke-Adb @('shell', "rm -f $remote/render-1.png") | Out-Null
        Invoke-Adb @('logcat', '-c') | Out-Null
        Invoke-Adb @('shell', "am start -n $package/droidtable.engine.EngineDebugActivity --es raw $raw --es xmp $xmp --ei max $max --ei repeat 1") | Out-Null
        $peak = 0; $log = ''; $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes)
        while ([DateTime]::UtcNow -lt $deadline) {
            Start-Sleep -Seconds 3
            $peak = [Math]::Max($peak, (Get-EnginePeakKiB))
            $log = (Invoke-Adb @('logcat', '-d', '-s', 'DROIDTABLE_E2E:I', '-s', 'AndroidRuntime:E')) -join "`n"
            if ($log -match 'still alive, done') { break }
            if (Test-AppCrash $log) { break } # crashed app process: do not wait out the timeout
        }
        $peak = [Math]::Max($peak, (Get-EnginePeakKiB))
        Set-Content -LiteralPath (Join-Path $dir 'logcat.txt') -Value $log -Encoding UTF8
        $entry = [ordered]@{ id = $id; mode = $mode; maxDimension = $max }
        if ($log -match '#1 case=\S+ outcome=(\S+) status=(\d+) stage=(\d+) native=(\d+) ms=(\d+) outputBytes=(\d+) rawUnchanged=(\S+) message=(.*)') {
            $entry.outcome = $Matches[1]; $entry.status = [int]$Matches[2]; $entry.milliseconds = [int]$Matches[5]
            $entry.outputBytes = [long]$Matches[6]; $entry.rawUnchanged = ($Matches[7] -eq 'true'); $entry.message = $Matches[8]
        } elseif (Test-AppCrash $log) { $entry.outcome = 'crash'; $entry.message = (Test-AppCrash $log) }
        else { $entry.outcome = 'no-result' }
        $entry.peakEngineRssMiB = [math]::Round($peak / 1024, 1)
        $remoteHashes = (Invoke-Adb @('shell', "sha256sum $remote/$raw $remote/$xmp")) -join ' '
        $entry.originalsUnchanged = ($remoteHashes -match $case.rawSha256) -and ($remoteHashes -match $case.xmpSha256)
        $png = Join-Path $dir 'render-1.png'
        if ($entry.outcome -eq 'success') {
            Invoke-Adb @('pull', "$remote/render-1.png", $png) | Out-Null
            $old = $env:OMP_NUM_THREADS
            try {
                if ($threadDependent -contains $id) { $env:OMP_NUM_THREADS = '1' } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
                $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
                $reference = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') `
                    -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') -FixtureId $id -MaxDimension $max)[-1]
            } finally { if ($null -eq $old) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $old } }
            $entry.reference = $reference
            $m = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $reference 'render-1\reference.png') -Second $png
            $entry.metrics = $m
            $violations = @()
            if ($m.meanAbsoluteError16Bit -gt $tolerance.meanAbsoluteError16Bit) { $violations += 'mean' }
            if ($m.rootMeanSquareError16Bit -gt $tolerance.rootMeanSquareError16Bit) { $violations += 'rmse' }
            if ($m.samplesAbove256 / $m.sampleCount -gt $tolerance.maxSamplesAbove256Fraction) { $violations += '>256' }
            if ($m.samplesAbove1024 / $m.sampleCount -gt $tolerance.maxSamplesAbove1024Fraction) { $violations += '>1024' }
            $entry.withinTolerance = $violations.Count -eq 0
            $entry.toleranceViolations = $violations
        }
        $results += $entry
        $m = $entry.metrics
        Write-Host ("{0} {1}: {2} {3:N1}s engineRSS={4} MiB originals={5} {6}" -f $id, $mode, $entry.outcome, ($entry.milliseconds / 1000),
            $entry.peakEngineRssMiB, $(if ($entry.originalsUnchanged -and $entry.rawUnchanged) { 'unchanged' } else { 'CHANGED' }),
            $(if ($m) { "mean={0:N3} max={1} >256={2} tolerance={3}" -f $m.meanAbsoluteError16Bit, $m.maxAbsoluteError16Bit, $m.samplesAbove256, $(if ($entry.withinTolerance) { 'PASS' } else { 'FAIL ' + ($entry.toleranceViolations -join ',') }) } else { '' }))
    }
}
$device = [ordered]@{
    model = ((Invoke-Adb @('shell', 'getprop ro.product.model')) -join '').Trim()
    android = ((Invoke-Adb @('shell', 'getprop ro.build.version.release')) -join '').Trim()
}
[ordered]@{ device = $device; results = $results } | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
if (@($results | Where-Object { $_.outcome -ne 'success' }).Count) { throw 'At least one app render failed' }
if (@($results | Where-Object { -not $_.originalsUnchanged -or -not $_.rawUnchanged }).Count) { throw 'An original file changed' }
if (@($results | Where-Object { -not $_.withinTolerance }).Count) { throw 'At least one render exceeds the Android tolerance policy' }
