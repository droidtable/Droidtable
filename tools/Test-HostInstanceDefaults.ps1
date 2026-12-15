param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-8136')
)

# Instance-aware module defaults (dd_host_module_defaults' priority, protocol 21): desktop's "new instance"
# (dt_iop_gui_duplicate -> dt_dev_module_duplicate, then dt_iop_gui_init -> reload_defaults) computes the defaults of a
# later, not-first instance. For exposure on a scene-referred RAW the first instance gets +0.7 EV, black -0.000244 and
# both compensations (exposure.c reload_defaults: multi_priority == 0, dt_iop_is_first_instance), a new instance 0 EV,
# black 0 and neither. A module whose reload_defaults ignores the instance (filmic rgb) must return the same bytes for
# both. The probe is run on a lone copy of each RAW (no sidecar) in the sigmoid workflow.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-instance-defaults\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$keys = 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_DEFAULTS_OP', 'DD_PROBE_DEFAULTS_PRIORITY'
$savedEnv = @{}
foreach ($key in $keys) { $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'

function Get-Defaults([string]$Raw, [string]$Op, [int]$Priority, [string]$Dir) {
    [void](New-Item -ItemType Directory -Path (Join-Path $Dir 'work'))
    $copy = Join-Path $Dir (Split-Path -Leaf $Raw)
    Copy-Item -LiteralPath $Raw -Destination $copy
    $env:DD_PROBE_SIDECAR = ''; $env:DD_PROBE_PREVIEW = '0'; $env:DD_PROBE_WORKFLOW = 'scene-referred (sigmoid)'
    $env:DD_PROBE_DEFAULTS_OP = $Op; $env:DD_PROBE_DEFAULTS_PRIORITY = "$Priority"
    $out = & $probe (Join-Path $HostRoot 'install\share\darktable') (Join-Path $HostRoot 'install\lib\darktable') (Join-Path $Dir 'work') $copy '256' 2>&1
    $code = $LASTEXITCODE
    Remove-Item -LiteralPath $copy
    [IO.File]::WriteAllText((Join-Path $Dir 'probe.log'), ($out -join "`n"))
    if ($code -ne 0) { throw "Probe failed ($code); see $Dir\probe.log" }
    $line = $out | Where-Object { $_ -match "^module-defaults op=$Op modversion=\d+ size=(\d+) hex=([0-9a-f]+)" } | Select-Object -First 1
    if (-not $line) { throw "No module defaults in $Dir\probe.log" }
    [void]($line -match 'hex=([0-9a-f]+)')
    $hex = $Matches[1]
    [byte[]]$bytes = for ($i = 0; $i -lt $hex.Length; $i += 2) { [Convert]::ToByte($hex.Substring($i, 2), 16) }
    return ,$bytes
}

function F([byte[]]$b, [int]$i) { [BitConverter]::ToSingle($b, $i * 4) }
function I([byte[]]$b, [int]$i) { [BitConverter]::ToInt32($b, $i * 4) }

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        $raw = Join-Path $local $fixture.rawPath
        $dir = Join-Path $run $id
        $first = Get-Defaults $raw 'exposure' 0 (Join-Path $dir 'exposure-0')
        $added = Get-Defaults $raw 'exposure' 2 (Join-Path $dir 'exposure-2')
        $filmicFirst = Get-Defaults $raw 'filmicrgb' 0 (Join-Path $dir 'filmic-0')
        $filmicAdded = Get-Defaults $raw 'filmicrgb' 1 (Join-Path $dir 'filmic-1')
        # dt_iop_exposure_params_t: mode, black, exposure, deflicker percentile, target, compensate bias, compensate hilite
        $entry = [ordered]@{
            id = $id
            firstGetsPlus07 = [math]::Abs((F $first 2) - 0.7) -lt 1e-6 -and (F $first 1) -eq [single]-0.000244140625 -and
                (I $first 5) -eq 1 -and (I $first 6) -eq 1
            newInstanceGetsZero = (F $added 2) -eq 0 -and (F $added 1) -eq 0 -and (I $added 5) -eq 0 -and (I $added 6) -eq 0
            restUnchanged = (I $first 0) -eq (I $added 0) -and (F $first 3) -eq (F $added 3) -and (F $first 4) -eq (F $added 4)
            filmicIndependent = [Convert]::ToBase64String($filmicFirst) -eq [Convert]::ToBase64String($filmicAdded)
        }
        $results += $entry
        Write-Host ("{0}: {1}" -f $id, (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] } |
            ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
    }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $run 'results.json') -Encoding utf8
$failed = @($results | Where-Object { $r = $_; @($r.Keys | Where-Object { $r[$_] -is [bool] -and -not $r[$_] }).Count -gt 0 })
if ($failed.Count -gt 0) { throw "Instance defaults proof failed; see $run" }
Write-Host "ALL PASS ($run)"
