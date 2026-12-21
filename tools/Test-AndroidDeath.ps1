param(
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [int]$MaxDimension = 512,
    [int]$TimeoutMinutes = 10,
    # install the debug APK first (app\build\outputs\apk\debug\app-debug.apk)
    [switch]$Install
)

# Step 2i: the engine process dies or hangs at every stage of a request. The UI process must
# survive, the request must fail explicitly with the reason, and the next request must work in
# a fresh engine process. Faults come from the debug-only FileFaultInjector (the engine process
# ends itself at a named stage), plus one real darktable exit(1) during native initialization.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'PhoneE2E.ps1')  # Test-AppCrash: fail fast on a crashed app process
$package = 'droidtable.app.debug'
$remote = "/sdcard/Android/data/$package/files"
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$case = @($inventory.cases | Where-Object id -eq 'canon-cr2-sample1')[0]
$run = Join-Path $local ('android-death\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$failures = New-Object Collections.Generic.List[string]

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $Adb @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "adb $($Arguments -join ' ') failed: $($out -join ' ')" }
    $out
}
function Fail([string]$Message) { $failures.Add($Message); Write-Host "FAIL: $Message" }
function Run-As([string]$Command) { Invoke-Adb @('shell', "run-as $package sh -c '$Command'") }

$devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count)" }
if ($Install) { Invoke-Adb @('install', '-r', (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')) | Out-Null }
Invoke-Adb @('shell', "mkdir -p $remote") | Out-Null
Invoke-Adb @('push', (Join-Path $local $case.rawPath), "$remote/sample1.cr2") | Out-Null
Invoke-Adb @('push', (Join-Path $local $case.xmpPath), "$remote/sample1.cr2.xmp") | Out-Null

function Start-Jobs([string]$Jobs, [string]$Name) {
    Invoke-Adb @('shell', "am force-stop $package") | Out-Null
    Invoke-Adb @('shell', "rm -f $remote/render-*.png") | Out-Null
    $since = ((Invoke-Adb @('shell', "date '+%m-%d %H:%M:%S.000'")) -join '').Trim()
    Invoke-Adb @('shell', "am start -n $package/droidtable.engine.EngineDebugActivity --es jobs '$Jobs'") | Out-Null
    $deadline = [DateTime]::UtcNow.AddMinutes($TimeoutMinutes); $log = ''
    while ([DateTime]::UtcNow -lt $deadline) {
        Start-Sleep -Seconds 3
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

function Read-Jobs([string]$Log) {
    foreach ($m in [regex]::Matches($Log, '#(\d+) case=(\S+) outcome=(\S+) status=(\d+) stage=(\d+) native=(\d+) ms=(\d+) outputBytes=(\d+) rawUnchanged=(\S+) message=(.*)')) {
        [pscustomobject]@{ n = [int]$m.Groups[1].Value; name = $m.Groups[2].Value; outcome = $m.Groups[3].Value; ms = [int]$m.Groups[7].Value
            outputBytes = [long]$m.Groups[8].Value; rawUnchanged = ($m.Groups[9].Value -eq 'true'); message = $m.Groups[10].Value.Trim() }
    }
}

function Test-Scenario([string]$Name, [string]$Fault, [string]$VictimOptions, [string]$ExpectedOutcome) {
    $victim = "victim|sample1.cr2|sample1.cr2.xmp|$MaxDimension" + $(if ($VictimOptions) { "|$VictimOptions" } else { '' })
    $recovery = "recovery|sample1.cr2|sample1.cr2.xmp|$MaxDimension"
    Run-As 'mkdir -p no_backup/droidtable' | Out-Null
    Run-As "echo $Fault > no_backup/droidtable/fault.txt" | Out-Null
    $log = Start-Jobs "$victim;$recovery" $Name
    $jobs = @(Read-Jobs $log)
    $v = $jobs | Where-Object name -eq 'victim'; $r = $jobs | Where-Object name -eq 'recovery'
    $uiStart = [regex]::Match($log, 'ui-process pid=(\d+) start').Groups[1].Value
    $uiEnd = [regex]::Match($log, 'ui-process pid=(\d+) still alive').Groups[1].Value
    $ok = $v -and $r -and $v.outcome -eq $ExpectedOutcome -and $r.outcome -eq 'success' -and $uiStart -and ($uiStart -eq $uiEnd) -and $v.outputBytes -eq 0
    Write-Host ("{0,-22} victim={1,-12} {2,6} ms  recovery={3,-8} {4,6} ms  ui pid {5}->{6}  {7}" -f $Name, $v.outcome, $v.ms, $r.outcome, $r.ms, $uiStart, $uiEnd,
        $(if ($ok) { 'ok' } else { 'UNEXPECTED' }))
    Write-Host "    reason reported to the UI: $($v.message)"
    if (-not $ok) { Fail "${Name}: expected victim $ExpectedOutcome and a successful recovery with the UI process alive" }
    elseif ($ExpectedOutcome -eq 'worker-died' -and $v.message -notmatch '\(') { Fail "${Name}: the death reason (exit info) did not reach the UI" }
    $staged = [int](((Run-As 'ls no_backup/droidtable/requests 2>/dev/null | wc -l') -join '').Trim())
    if ($staged -ne 0) { Fail "${Name}: $staged staging directories left after recovery" }
}

# 20 s limit for the hang: staging and open take a few seconds, then the injected hang
Test-Scenario 'init-exit' 'initialize:exit' '' 'worker-died'
Test-Scenario 'init-kill' 'initialize:kill' '' 'worker-died'
Test-Scenario 'staging-kill' 'stage:kill' '' 'worker-died'
Test-Scenario 'decode-exit' 'open:exit' '' 'worker-died'
Test-Scenario 'render-kill' 'render:kill' '' 'worker-died'
Test-Scenario 'render-exit' 'render:exit' '' 'worker-died'
Test-Scenario 'export-kill' 'deliver:kill' '' 'worker-died'
Test-Scenario 'render-hang-timeout' 'render:hang' 'timeout=20000' 'timeout'

# Real darktable exit(1) during native initialization: invalid white-balance presets.
$dir = ((Run-As 'ls no_backup/droidtable') | Where-Object { $_ -like 'engine-*' } | Select-Object -First 1)
if ($dir) {
    Run-As "echo [] > no_backup/droidtable/$dir/share/darktable/wb_presets.json" | Out-Null
    $log = Start-Jobs "victim|sample1.cr2|sample1.cr2.xmp|$MaxDimension" 'native-init-exit'
    $v = @(Read-Jobs $log)[0]
    Write-Host ("{0,-22} victim={1,-12} {2,6} ms   reason: {3}" -f 'native-init-exit', $v.outcome, $v.ms, $v.message)
    if ($v.outcome -ne 'worker-died') { Fail "native-init-exit: expected worker-died, got $($v.outcome)" }
    Run-As "rm -rf no_backup/droidtable/$dir" | Out-Null
    $log = Start-Jobs "recovery|sample1.cr2|sample1.cr2.xmp|$MaxDimension" 'native-init-exit-recovery'
    $r = @(Read-Jobs $log)[0]
    Write-Host ("{0,-22} recovery after repair: {1} {2} ms" -f 'native-init-exit', $r.outcome, $r.ms)
    if ($r.outcome -ne 'success') { Fail 'native-init-exit: no recovery after repairing the extraction' }
} else { Fail 'No engine extraction found for the native initialization scenario' }

Write-Host "Results: $run"
if ($failures.Count) { throw "$($failures.Count) check(s) failed:`n  " + ($failures -join "`n  ") }
Write-Host 'All death and timeout checks passed'
