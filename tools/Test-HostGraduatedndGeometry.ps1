param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [int]$Grid = 65,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Graduated density line frame (dd_host_module_geometry). graduatednd positions its line in its own buffer (right
# after crop in the pipe), like desktop's _set_grad_from_points (distort_backtransform DIR_FORW_EXCL). Per fixture and
# case (none, a crop, a crop plus an orientation change) a probe run applies the case's geometry edits, then the
# graduatednd instance at density 0 and then density 3 (hardness 100, rotation 30, offset 40), renders the previews
# and dumps the module geometry and the pipe-input mask geometry. tools/check_graduatednd_geometry.py checks the
# grid's round trip, the identity map (no distorting module after graduatednd) and that the darkened pixels lie on
# the side of the line the grid predicts; the pipe-input frame is reported for the record.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-graduatednd-geometry\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW',
    'DD_PROBE_MASK_GEOMETRY', 'DD_PROBE_MODULE_GEOMETRY') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
$resources = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'))

function Invoke-Native([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File
    $info.Arguments = ($Arguments | ForEach-Object { '"' + (($_ -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }) -join ' '
    $info.WorkingDirectory = $Work
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $p = New-Object System.Diagnostics.Process; $p.StartInfo = $info
    try {
        [void]$p.Start()
        $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
        $p.WaitForExit()
        [IO.File]::WriteAllText($Log, $out.Result + "`n" + $err.Result)
        if ($p.ExitCode -ne 0) { throw "Native command failed ($($p.ExitCode)); see $Log" }
    } finally { $p.Dispose() }
}

function Write-Floats([string]$Path, [single[]]$Values) {
    $bytes = New-Object byte[] (4 * $Values.Count)
    for ($i = 0; $i -lt $Values.Count; $i++) { [Array]::Copy([BitConverter]::GetBytes($Values[$i]), 0, $bytes, 4 * $i, 4) }
    [IO.File]::WriteAllBytes($Path, $bytes)
}

$line = @{ hardness = 100.0; rotation = 30.0; offset = 40.0; density = 3.0 }
# crop v1: cx, cy, cw, ch (floats), ratio_n, ratio_d (ints); flip v2: orientation (int, 6 = rotate 90 clockwise)
$cases = @(
    @{ name = 'plain'; crop = $null; flip = $null },
    @{ name = 'crop'; crop = @(0.1, 0.15, 0.8, 0.9); flip = $null },
    @{ name = 'crop-flip'; crop = @(0.2, 0.05, 0.95, 0.7); flip = 6 }
)

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)[0]
        if (-not $fixture) { throw "Unknown fixture: $id" }
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        if ($id -eq 'canon-cr2-sample1') { $xmp = Join-Path $root 'docs\sample1.cr2.xmp' }
        # any enabled distorting module after graduatednd (framing) would make the map non-identity
        $laterDistort = Select-String -LiteralPath $xmp -Pattern 'darktable:operation="borders"' -Quiet
        foreach ($case in $cases) {
            $dir = Join-Path $run "$id-$($case.name)"
            $work = Join-Path $dir 'engine'
            [void](New-Item -ItemType Directory -Path $work)
            $entry = [ordered]@{ id = $id; case = $case.name }
            $probeArgs = $resources + @($work, $raw, "$Dimension")
            $groups = 0
            if ($case.flip -ne $null) {
                $flipParams = Join-Path $dir 'flip.bin'
                [IO.File]::WriteAllBytes($flipParams, [BitConverter]::GetBytes([int]$case.flip))
                $probeArgs += @('flip', $flipParams, '0:on'); $groups++
            }
            if ($case.crop) {
                $cropParams = Join-Path $dir 'crop.bin'
                $bytes = New-Object byte[] 24
                for ($i = 0; $i -lt 4; $i++) { [Array]::Copy([BitConverter]::GetBytes([single]$case.crop[$i]), 0, $bytes, 4 * $i, 4) }
                [IO.File]::WriteAllBytes($cropParams, $bytes)
                $probeArgs += @('crop', $cropParams, '0:on'); $groups++
            }
            $zero = Join-Path $dir 'graduatednd-0.bin'
            Write-Floats $zero @(0.0, $line.hardness, $line.rotation, $line.offset, 0.0, 0.0)
            $dense = Join-Path $dir 'graduatednd-3.bin'
            Write-Floats $dense @($line.density, $line.hardness, $line.rotation, $line.offset, 0.0, 0.0)
            $probeArgs += @('graduatednd', $zero, '0:on', 'graduatednd', $dense, '0')
            $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
            $env:DD_PROBE_MASK_GEOMETRY = "$Grid"; $env:DD_PROBE_MODULE_GEOMETRY = "${Grid}:graduatednd:0"
            Invoke-Native $probe $probeArgs $work (Join-Path $work 'probe.log')

            $checkArgs = @((Join-Path $work 'module-geometry.txt'),
                '--before', (Join-Path $work "preview-$($groups + 1).png"), '--after', (Join-Path $work "preview-$($groups + 2).png"),
                '--density', "$($line.density)", '--hardness', "$($line.hardness)", '--rotation', "$($line.rotation)",
                '--offset', "$($line.offset)", '--mask-geometry', (Join-Path $work 'mask-geometry.txt'))
            if (-not $laterDistort) { $checkArgs += '--expect-identity' }
            $report = & $python -B (Join-Path $PSScriptRoot 'check_graduatednd_geometry.py') @checkArgs
            $entry.check = $LASTEXITCODE -eq 0
            [IO.File]::WriteAllLines((Join-Path $dir 'check.txt'), [string[]]$report)
            $entry.report = @($report)
            Write-Host "$id $($case.name):"; $report | ForEach-Object { Write-Host "  $_" }
            $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
            $results += $entry
        }
    }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$results | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
if (@($results | Where-Object { -not $_.check -or -not $_.rawUnchanged }).Count) { throw 'At least one graduatednd geometry proof failed' }
