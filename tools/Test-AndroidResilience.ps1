param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [ValidateSet('Failures', 'Cycles', 'Mixed', 'All')][string]$Part = 'All',
    [int]$Cycles = 10,
    [int]$MaxDimension = 512,
    [int]$TimeoutMinutes = 30,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Step 2i: failure handling and repeated lifecycles through the app path.
#  Failures: recoverable bad inputs must come back as explicit errors and leave the
#            engine usable. All jobs run in ONE engine process; a good render before and
#            after must agree, nothing may be left in staging, no descriptor may leak.
#  Cycles:   N good renders in one engine process; memory, descriptors, threads and latency
#            must stay flat, and the first and last output must agree.
# Needs the debug APK with EngineDebugActivity and the private fixture sample1.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq 'canon-cr2-sample1')[0]
$rawLocal = Join-Path $local $case.rawPath; $xmpLocal = Join-Path $local $case.xmpPath
$run = Join-Path $local ('android-resilience\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$failures = New-Object Collections.Generic.List[string]

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}
function Fail([string]$Message) { $failures.Add($Message); Write-Host "FAIL: $Message" }
function Write-Utf8([string]$Path, [string]$Text) { [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding $false)) }

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null

function Start-Jobs([string]$Jobs, [string]$Name) {
    # Returns the logcat text of one harness launch (one fresh engine process). `logcat -c` can take
    # effect late on a busy device and swallow the first job's lines, so read from a device timestamp.
    Invoke-Adb @('shell', "am force-stop $package") | Out-Null
    Invoke-Adb @('shell', "rm -f $remote/render-*.png") | Out-Null
    $since = ((Invoke-Adb @('shell', "date '+%m-%d %H:%M:%S.000'")) -join '').Trim()
    Invoke-Adb @('shell', "am start -n $package/droidtable.engine.EngineDebugActivity --es jobs '$Jobs'") | Out-Null
    $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes); $log = ''
    while ([DateTime]::UtcNow -lt $deadline) {
        Start-Sleep -Seconds 4
        $log = (Invoke-Adb @('logcat', '-d', '-T', $since, '-s', 'DROIDTABLE_E2E:I', 'DroidtableEngine:I', '-s', 'AndroidRuntime:E')) -join "`n"
        if ($log -match 'still alive, done') { break }
    if (Test-AppCrash $log) { break } # crashed app process: do not wait out the timeout
    }
    Set-Content -LiteralPath (Join-Path $run "$Name.logcat.txt") -Value $log -Encoding UTF8
    if ($log -notmatch 'still alive, done') {
    $crash = Test-AppCrash $log
    if ($crash) { Fail "$Name crashed: $crash (see $Name.logcat.txt)" } else { Fail "$Name did not finish within $TimeoutMinutes minutes" }
}
    $log
}

function Read-Results([string]$Log) {
    $jobs = @()
    foreach ($m in [regex]::Matches($Log, '#(\d+) case=(\S+) outcome=(\S+) status=(\d+) stage=(\d+) native=(\d+) ms=(\d+) outputBytes=(\d+) rawUnchanged=(\S+) message=(.*)')) {
        $jobs += [pscustomobject]@{ n = [int]$m.Groups[1].Value; name = $m.Groups[2].Value; outcome = $m.Groups[3].Value
            status = [int]$m.Groups[4].Value; stage = [int]$m.Groups[5].Value; ms = [int]$m.Groups[7].Value
            outputBytes = [long]$m.Groups[8].Value; rawUnchanged = ($m.Groups[9].Value -eq 'true'); message = $m.Groups[10].Value.Trim() }
    }
    $stats = @()
    foreach ($m in [regex]::Matches($Log, 'DroidtableEngine: Request \S+: (\S+) .*\[pid=(\d+) rssKiB=(\d+) peakKiB=(\d+) threads=(\d+) fds=(\d+)\]')) {
        $stats += [pscustomobject]@{ outcome = $m.Groups[1].Value; pid = [int]$m.Groups[2].Value; rssKiB = [int]$m.Groups[3].Value
            peakKiB = [int]$m.Groups[4].Value; threads = [int]$m.Groups[5].Value; fds = [int]$m.Groups[6].Value }
    }
    [pscustomobject]@{ jobs = $jobs; stats = $stats }
}

function Compare-Renders([int]$First, [int]$Second, [string]$Name) {
    $a = Join-Path $run "$Name-$First.png"; $b = Join-Path $run "$Name-$Second.png"
    Invoke-Adb @('pull', "$remote/render-$First.png", $a) | Out-Null
    Invoke-Adb @('pull', "$remote/render-$Second.png", $b) | Out-Null
    & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $a -Second $b
}

function Get-StagingCount {
    $text = (Invoke-Adb @('shell', "run-as $package sh -c 'ls no_backup/droidtable/requests 2>/dev/null | wc -l'")) -join ''
    [int]($text.Trim())
}

# Inputs: the good fixture plus broken variants of it.
Invoke-Adb @('push', $rawLocal, "$remote/sample1.cr2") | Out-Null
Invoke-Adb @('push', $xmpLocal, "$remote/sample1.cr2.xmp") | Out-Null
$variants = Join-Path $run 'variants'; [void](New-Item -ItemType Directory -Path $variants)
$xmp = [IO.File]::ReadAllText($xmpLocal)
Write-Utf8 (Join-Path $variants 'missing-module.xmp') ($xmp -replace 'darktable:operation="demosaic"', 'darktable:operation="nosuchmodule"')
Write-Utf8 (Join-Path $variants 'future-version.xmp') ([regex]::Replace($xmp, 'darktable:modversion="\d+"', 'darktable:modversion="99"', 1))
Write-Utf8 (Join-Path $variants 'truncated.xmp') $xmp.Substring(0, [int]($xmp.Length * 0.4))
Write-Utf8 (Join-Path $variants 'garbage.xmp') 'this is not an xmp sidecar'
[IO.File]::WriteAllBytes((Join-Path $variants 'empty.xmp'), [byte[]]@())
$rawBytes = [IO.File]::ReadAllBytes($rawLocal)
[IO.File]::WriteAllBytes((Join-Path $variants 'truncated.cr2'), $rawBytes[0..(3MB - 1)])
$random = New-Object Random 42; $garbage = New-Object byte[] 4096; $random.NextBytes($garbage)
[IO.File]::WriteAllBytes((Join-Path $variants 'garbage.cr2'), $garbage)
foreach ($file in Get-ChildItem $variants -File) { Invoke-Adb @('push', $file.FullName, "$remote/$($file.Name)") | Out-Null }

if ($Part -in @('Failures', 'All')) {
    $d = $MaxDimension; $g = "sample1.cr2|sample1.cr2.xmp|$d"
    # name | expected outcome | expected dd_status (-1: any non-zero) | job spec
    $plan = @(
        @('good-before', 'success', 0, "good-before|$g"),
        @('history-missing-module', 'native-error', 6, "history-missing-module|sample1.cr2|missing-module.xmp|$d"),
        @('history-future-version', 'native-error', 7, "history-future-version|sample1.cr2|future-version.xmp|$d"),
        @('xmp-truncated', 'native-error', 5, "xmp-truncated|sample1.cr2|truncated.xmp|$d"),
        @('xmp-garbage', 'native-error', 5, "xmp-garbage|sample1.cr2|garbage.xmp|$d"),
        @('xmp-empty', 'native-error', 5, "xmp-empty|sample1.cr2|empty.xmp|$d"),
        @('raw-truncated', 'native-error', -1, "raw-truncated|truncated.cr2|sample1.cr2.xmp|$d"),
        @('raw-garbage', 'native-error', -1, "raw-garbage|garbage.cr2|sample1.cr2.xmp|$d"),
        @('output-read-only', 'io-error', 0, "output-read-only|$g|ro"),
        @('good-after', 'success', 0, "good-after|$g")
    )
    $log = Start-Jobs (($plan | ForEach-Object { $_[3] }) -join ';') 'failures'
    $result = Read-Results $log
    Write-Host '== Failure cases (one engine process)'
    foreach ($p in $plan) {
        $job = $result.jobs | Where-Object name -eq $p[0] | Select-Object -First 1
        if (-not $job) { Fail "$($p[0]): no result"; continue }
        $ok = ($job.outcome -eq $p[1]) -and ($p[2] -eq -1 -or $job.status -eq $p[2] -or $p[1] -eq 'io-error') -and $job.rawUnchanged
        if ($p[2] -eq -1 -and $job.status -eq 0) { $ok = $false }
        if ($p[1] -ne 'success' -and $job.outputBytes -gt 0 -and $p[1] -ne 'io-error') { $ok = $false }
        Write-Host ("{0,-24} {1,-13} status={2} stage={3} {4,6} ms  {5}  {6}" -f $p[0], $job.outcome, $job.status, $job.stage, $job.ms,
            $(if ($ok) { 'ok' } else { 'UNEXPECTED' }), $job.message)
        if (-not $ok) { Fail "$($p[0]): expected $($p[1]) status $($p[2]), got $($job.outcome) status $($job.status)" }
    }
    $pids = @($result.stats.pid | Sort-Object -Unique)
    if ($pids.Count -ne 1) { Fail "Expected one engine process, saw pids $($pids -join ',')" }
    if ($result.jobs | Where-Object { $_.outcome -in @('worker-died', 'unavailable') }) { Fail 'The engine died on a recoverable error' }
    $fdFirst = $result.stats[0].fds; $fdLast = $result.stats[-1].fds
    Write-Host "engine pid(s)=$($pids -join ',') fds first=$fdFirst last=$fdLast threads first=$($result.stats[0].threads) last=$($result.stats[-1].threads)"
    if ($fdLast -gt $fdFirst + 2) { Fail "Descriptors leaked across failures: $fdFirst -> $fdLast" }
    $staged = Get-StagingCount
    if ($staged -ne 0) { Fail "$staged staging directories left behind" }
    $before = ($result.jobs | Where-Object name -eq 'good-before').n; $after = ($result.jobs | Where-Object name -eq 'good-after').n
    if ($before -and $after) {
        $m = Compare-Renders $before $after 'failures'
        Write-Host ("good render before/after the failures: changed={0} max={1}" -f $m.changedSamples, $m.maxAbsoluteError16Bit)
        if ($m.maxAbsoluteError16Bit -gt 2 -or $m.changedSamples -gt 1000) { Fail 'Render after the failures differs from the render before' }
    }
}

if ($Part -in @('Cycles', 'All')) {
    $jobs = (1..$Cycles | ForEach-Object { "cycle$_|sample1.cr2|sample1.cr2.xmp|$MaxDimension" }) -join ';'
    $log = Start-Jobs $jobs 'cycles'
    $result = Read-Results $log
    Write-Host "== $Cycles repeated lifecycles (one engine process)"
    $i = 0
    foreach ($job in $result.jobs) {
        $s = $result.stats[$i++]
        Write-Host ("cycle {0,2}: {1} {2,6} ms  rss={3,5} MiB peak={4,5} MiB threads={5} fds={6}" -f $job.n, $job.outcome, $job.ms,
            [int]($s.rssKiB / 1024), [int]($s.peakKiB / 1024), $s.threads, $s.fds)
    }
    if (@($result.jobs | Where-Object { $_.outcome -ne 'success' }).Count -or $result.jobs.Count -ne $Cycles) { Fail 'Not every cycle succeeded' }
    elseif ($result.stats.Count -ge 3) {
        $pids = @($result.stats.pid | Sort-Object -Unique)
        if ($pids.Count -ne 1) { Fail "Expected one engine process, saw pids $($pids -join ',')" }
        $s = $result.stats
        # the first cycles warm caches; compare the last cycle with the second
        if ($s[-1].fds -gt $s[1].fds + 2) { Fail "Descriptor growth: $($s[1].fds) -> $($s[-1].fds)" }
        if ($s[-1].threads -gt $s[1].threads + 2) { Fail "Thread growth: $($s[1].threads) -> $($s[-1].threads)" }
        if ($s[-1].peakKiB -gt $s[1].peakKiB * 1.10) { Fail "Peak memory grew by more than 10%: $([int]($s[1].peakKiB/1024)) -> $([int]($s[-1].peakKiB/1024)) MiB" }
        if ($s[-1].rssKiB -gt $s[1].rssKiB * 1.25) { Fail "Resident memory grew by more than 25%: $([int]($s[1].rssKiB/1024)) -> $([int]($s[-1].rssKiB/1024)) MiB" }
        $times = @($result.jobs | Select-Object -Skip 1 | ForEach-Object ms)
        if (($times | Measure-Object -Maximum).Maximum -gt ($times | Measure-Object -Minimum).Minimum * 1.5) { Fail 'Latency varies by more than 50% between cycles' }
    }
    if ((Get-StagingCount) -ne 0) { Fail 'Staging directories left behind' }
    $m = Compare-Renders 1 $Cycles 'cycles'
    Write-Host ("first vs last output: changed={0} max={1}" -f $m.changedSamples, $m.maxAbsoluteError16Bit)
    if ($m.maxAbsoluteError16Bit -gt 2 -or $m.changedSamples -gt 1000) { Fail 'First and last cycle outputs differ' }
}

if ($Part -in @('Mixed', 'All')) {
    # Different RAWs one after the other in one engine process: a cached buffer or id of a closed
    # image must never be served for the next one.
    $others = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136') | ForEach-Object { @($inventory.cases | Where-Object id -eq $_)[0] }
    foreach ($other in $others) {
        Invoke-Adb @('push', (Join-Path $local $other.rawPath), "$remote/$(Split-Path -Leaf $other.rawPath)") | Out-Null
        Invoke-Adb @('push', (Join-Path $local $other.xmpPath), "$remote/$(Split-Path -Leaf $other.xmpPath)") | Out-Null
    }
    $b = $others[0]; $c = $others[1]
    $bRaw = Split-Path -Leaf $b.rawPath; $bXmp = Split-Path -Leaf $b.xmpPath; $cRaw = Split-Path -Leaf $c.rawPath; $cXmp = Split-Path -Leaf $c.xmpPath
    $d = $MaxDimension
    $order = @("A1|sample1.cr2|sample1.cr2.xmp|$d", "B1|$bRaw|$bXmp|$d", "C1|$cRaw|$cXmp|$d", "A2|sample1.cr2|sample1.cr2.xmp|$d", "B2|$bRaw|$bXmp|$d", "C2|$cRaw|$cXmp|$d")
    $log = Start-Jobs ($order -join ';') 'mixed'
    $result = Read-Results $log
    Write-Host '== Different images alternating (one engine process)'
    foreach ($job in $result.jobs) { Write-Host ("{0} {1,-4} {2} {3,6} ms output={4} bytes" -f $job.n, $job.name, $job.outcome, $job.ms, $job.outputBytes) }
    if (@($result.jobs | Where-Object { $_.outcome -ne 'success' }).Count -or $result.jobs.Count -ne $order.Count) { Fail 'Not every mixed render succeeded' }
    else {
        if (@($result.stats.pid | Sort-Object -Unique).Count -ne 1) { Fail 'Expected one engine process' }
        $pairs = @(@(1, 4, 'sample1', 2), @(2, 5, 'IMG_7894', 20), @(3, 6, 'IMG_8136', 20))
        foreach ($p in $pairs) {
            $m = Compare-Renders $p[0] $p[1] "mixed-$($p[2])"
            Write-Host ("{0}: first vs second render of the same image: changed={1} max={2} mean={3:N4}" -f $p[2], $m.changedSamples, $m.maxAbsoluteError16Bit, $m.meanAbsoluteError16Bit)
            # sample1 is repeatable; the two masked fixtures depend on the thread count (docs/native-engine.md)
            if ($m.maxAbsoluteError16Bit -gt $p[3] -or $m.meanAbsoluteError16Bit -gt 1) { Fail "$($p[2]): second render differs from the first" }
        }
        # Different images must give different outputs (a stale buffer would repeat the first image).
        $first = $result.jobs | Where-Object name -in @('A1', 'B1', 'C1')
        if (@($first.outputBytes | Sort-Object -Unique).Count -ne 3) { Fail 'Different images produced outputs of identical size' }
    }
}

Write-Host "Results: $run"
if ($failures.Count) { throw "$($failures.Count) check(s) failed:`n  " + ($failures -join "`n  ") }
Write-Host 'All resilience checks passed'
