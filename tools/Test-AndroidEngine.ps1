param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$NdkVersion = '29.0.14206865',
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [ValidateRange(0, 32768)][int]$MaxDimension = 2048,
    [int]$Threads = 0,
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [string]$BuildDirectory,
    # engine package zip from New-EnginePackage.ps1; staged instead of the build tree
    [string]$Package,
    [switch]$SkipPush
)

# Step 2f: render the fixtures on the connected Android device with the
# cross-built GTK-free engine and compare against desktop darktable-cli.
# $Threads = 0 uses all cores; 1 forces single-threaded OpenMP.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$build = if ($BuildDirectory) { $BuildDirectory } else { Join-Path $HostRoot 'build-android' }
$deps = Join-Path $HostRoot 'android-deps\arm64-android-darkdroid\lib'
$prebuilt = Join-Path $HostRoot "android-sdk\ndk\$NdkVersion\toolchains\llvm\prebuilt\windows-x86_64"
$remote = '/data/local/tmp/darkdroid'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$tolerance = (Get-Content (Join-Path $root 'compatibility\comparison-policy.json') -Raw | ConvertFrom-Json).androidComparison.acceptance
$run = Join-Path $local ('android\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)

function Invoke-Adb([string[]]$Arguments) {
    # adb writes progress to stderr; Windows PowerShell would treat it as an error
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE }
    finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }

if (-not $SkipPush) {
    $stage = Join-Path $HostRoot 'android-stage'
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    if ($Package) {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [IO.Compression.ZipFile]::ExtractToDirectory((Resolve-Path -LiteralPath $Package).Path, $stage)
        [void](New-Item -ItemType Directory -Path (Join-Path $stage 'fixtures'))
    } else {
        foreach ($d in @('lib', 'lib\darktable\plugins\imageio\format', 'bin', 'share', 'fixtures')) {
            [void](New-Item -ItemType Directory -Path (Join-Path $stage $d) -Force)
        }
        $excluded = @((Get-Content (Join-Path $root 'compatibility\engine-excluded-libraries.json') -Raw | ConvertFrom-Json).libraries)
        Get-ChildItem $deps -Filter '*.so' -File | Where-Object { $excluded -notcontains $_.Name } | Copy-Item -Destination (Join-Path $stage 'lib')
        Copy-Item (Join-Path $build 'bin\libdarktable.so') (Join-Path $stage 'lib')
        Copy-Item (Join-Path $build 'darkdroid-host\libdarkdroid_host.so') (Join-Path $stage 'lib')
        Copy-Item (Join-Path $build 'darkdroid-host\libdarkdroid_jni.so') (Join-Path $stage 'lib')
        Copy-Item (Join-Path $prebuilt 'sysroot\usr\lib\aarch64-linux-android\libc++_shared.so') (Join-Path $stage 'lib')
        Get-ChildItem (Join-Path $prebuilt 'lib\clang') -Recurse -Filter 'libomp.so' | Where-Object FullName -match '\\aarch64\\' |
            Copy-Item -Destination (Join-Path $stage 'lib')
        Get-ChildItem (Join-Path $build 'lib\darktable\plugins') -Filter '*.so' -File | Copy-Item -Destination (Join-Path $stage 'lib\darktable\plugins')
        Copy-Item (Join-Path $build 'lib\darktable\plugins\imageio\format\libpng.so') (Join-Path $stage 'lib\darktable\plugins\imageio\format')
        Copy-Item (Join-Path $build 'darkdroid-host\darkdroid_host_smoke') (Join-Path $stage 'bin')
        # darktable data files are platform independent; reuse the desktop 5.6.2 install
        Copy-Item (Join-Path $HostRoot 'install\share\darktable') (Join-Path $stage 'share') -Recurse
        Copy-Item (Join-Path $HostRoot 'install\share\lensfun') (Join-Path $stage 'share') -Recurse
    }
    foreach ($id in $FixtureIds) {
        $case = @($inventory.cases | Where-Object id -eq $id)[0]
        $dir = Join-Path $stage "fixtures\$id"; [void](New-Item -ItemType Directory -Path $dir)
        Copy-Item (Join-Path $local $case.rawPath), (Join-Path $local $case.xmpPath) $dir
    }
    Invoke-Adb @('shell', "rm -rf $remote && mkdir -p $remote") | Out-Null
    Invoke-Adb @('push', "$stage\.", "$remote/") | Out-Null
    Invoke-Adb @('shell', "chmod 755 $remote/bin/darkdroid_host_smoke") | Out-Null
}

# darktable's denoiseprofile output depends on the thread count, and desktop
# multithreaded renders of these fixtures are not repeatable: compare them
# single-threaded on both sides.
$threadDependent = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136')
$results = @()
foreach ($id in $FixtureIds) {
    $case = @($inventory.cases | Where-Object id -eq $id)[0]
    $raw = Split-Path -Leaf $case.rawPath; $xmp = Split-Path -Leaf $case.xmpPath
    $work = "$remote/work/$id"
    $caseThreads = if ($threadDependent -contains $id) { 1 } else { $Threads }
    $omp = if ($caseThreads -gt 0) { "OMP_NUM_THREADS=$caseThreads " } else { '' }
    $command = "rm -rf $work && mkdir -p $work && cd $remote && " +
        "start=`$(date +%s%N) && LD_LIBRARY_PATH=$remote/lib $omp/system/bin/time -v ./bin/darkdroid_host_smoke " +
        "$remote/share/darktable $remote/lib/darktable $work $remote/fixtures/$id/$raw $remote/fixtures/$id/$xmp " +
        "$MaxDimension 1 0 0 0 none > $work/stdout.txt 2> $work/stderr.txt; code=`$?; end=`$(date +%s%N); " +
        "echo EXIT=`$code MS=`$(( (end-start)/1000000 ))"
    $status = (Invoke-Adb @('shell', $command)) -join ' '
    $dir = Join-Path $run $id; [void](New-Item -ItemType Directory -Path $dir)
    Invoke-Adb @('pull', "$work/.", $dir) | Out-Null
    $exit = if ($status -match 'EXIT=(\d+)') { [int]$Matches[1] } else { -1 }
    $ms = if ($status -match 'MS=(\d+)') { [int]$Matches[1] } else { -1 }
    # toybox time -v: 'Real time (s): 8.35' and 'Max RSS (KiB): 1830664'
    $real = (Select-String -Path (Join-Path $dir 'stderr.txt') -Pattern 'Real time \(s\):\s*([\d.]+)' |
        ForEach-Object { [double]$_.Matches[0].Groups[1].Value } | Select-Object -First 1)
    if ($real) { $ms = [int]($real * 1000) }
    $rss = (Select-String -Path (Join-Path $dir 'stderr.txt') -Pattern 'Max RSS \(KiB\):\s*(\d+)' |
        ForEach-Object { [int]$_.Matches[0].Groups[1].Value } | Select-Object -First 1)
    $entry = [ordered]@{ id = $id; threads = $caseThreads; exit = $exit; milliseconds = $ms; peakRssMiB = if ($rss) { [math]::Round($rss / 1024, 1) } else { $null } }
    $png = Join-Path $dir 'render-1.png'
    if ($exit -eq 0 -and (Test-Path -LiteralPath $png)) {
        $old = $env:OMP_NUM_THREADS
        try {
            if ($caseThreads -gt 0) { $env:OMP_NUM_THREADS = "$caseThreads" } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
            $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
            $reference = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') `
                -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') -FixtureId $id -MaxDimension $MaxDimension)[-1]
        } finally { if ($null -eq $old) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $old } }
        $entry.reference = $reference
        $entry.metrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $reference 'render-1\reference.png') -Second $png
        $m = $entry.metrics
        $violations = @()
        if ($m.meanAbsoluteError16Bit -gt $tolerance.meanAbsoluteError16Bit) { $violations += 'mean' }
        if ($m.rootMeanSquareError16Bit -gt $tolerance.rootMeanSquareError16Bit) { $violations += 'rmse' }
        if ($null -ne $tolerance.maxAbsoluteError16Bit -and $m.maxAbsoluteError16Bit -gt $tolerance.maxAbsoluteError16Bit) { $violations += 'max' }
        if ($m.samplesAbove256 / $m.sampleCount -gt $tolerance.maxSamplesAbove256Fraction) { $violations += '>256' }
        if ($m.samplesAbove1024 / $m.sampleCount -gt $tolerance.maxSamplesAbove1024Fraction) { $violations += '>1024' }
        $entry.withinTolerance = $violations.Count -eq 0
        $entry.toleranceViolations = $violations
    }
    $entry.stdout = @(Get-Content (Join-Path $dir 'stdout.txt') -ErrorAction SilentlyContinue | Select-String 'status=' | ForEach-Object Line)
    $results += $entry
    $m = $entry.metrics
    Write-Host ("{0}: exit={1} time={2:N1}s peakRSS={3} MiB {4}" -f $id, $exit, ($ms / 1000), $entry.peakRssMiB,
        $(if ($m) { "changed={0:P2} max={1} mean={2:N3} >256={3} tolerance={4}" -f ($m.changedSamples / $m.sampleCount), $m.maxAbsoluteError16Bit, $m.meanAbsoluteError16Bit, $m.samplesAbove256, $(if ($entry.withinTolerance) { 'PASS' } else { 'FAIL ' + ($entry.toleranceViolations -join ',') }) } else { '(no render)' }))
}
$device = [ordered]@{
    model = ((Invoke-Adb @('shell', 'getprop ro.product.model')) -join '').Trim()
    android = ((Invoke-Adb @('shell', 'getprop ro.build.version.release')) -join '').Trim()
    soc = ((Invoke-Adb @('shell', 'getprop ro.soc.model')) -join '').Trim()
}
[ordered]@{ device = $device; maxDimension = $MaxDimension; threads = $Threads; results = $results } |
    ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
if (@($results | Where-Object { $_.exit -ne 0 }).Count) { throw 'At least one device render failed' }
if (@($results | Where-Object { -not $_.withinTolerance }).Count) { throw 'At least one device render exceeds the Android tolerance policy' }
