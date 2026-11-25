param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136', 'canon-cr2-sample1'),
    [int]$Dimension = 1024,
    [int]$Grid = 65,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Mask coordinate geometry (Roadmap_mask.md M3, dd_host_mask_geometry). Per fixture and case:
#   1. a probe run clears the masked exposure instance's drawn mask (a clean sidecar to draw on);
#   2. a probe run on that sidecar applies the case's geometry edits (none, or a crop), then draws one circle
#      (or, Roadmap_mask.md M3b, a 6-corner path with a sharp corner and per-corner borders, or a brush stroke —
#      the app's own MaskCurves output, see MaskCurvesTest) on the instance (+2 EV, plain drawn mask), renders
#      previews before/after and dumps the geometry;
#   3. tools/check_mask_geometry.py checks the grid's round trip, the analytic rawprepare/orientation/crop
#      golden, and that the shape's rendered pixels sit where the grid predicts.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-mask-geometry\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_MASK_GEOMETRY') {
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

function New-MaskEdit([string]$Xmp, [string]$Operation, [int]$Priority, [string]$Prefix, [string]$SpecJson) {
    [void](New-Item -ItemType Directory -Path $Prefix -Force)
    $specPath = Join-Path $Prefix 'spec.json'
    [IO.File]::WriteAllText($specPath, $SpecJson, (New-Object Text.UTF8Encoding($false)))
    $out = & $python -B (Join-Path $PSScriptRoot 'prepare_mask_edit.py') $Xmp $Operation $Priority $Prefix --spec $specPath
    if ($LASTEXITCODE -ne 0) { throw "prepare_mask_edit failed: $out" }
    return ($out | ConvertFrom-Json)
}

$helper = Join-Path $run 'patch_edit.py'
[IO.File]::WriteAllText($helper, @'
import struct, sys
if sys.argv[1] == "circle":
    p = bytearray(open(sys.argv[2], "rb").read())
    struct.pack_into("<f", p, 8, struct.unpack_from("<f", p, 8)[0] + float(sys.argv[4]))
    open(sys.argv[2], "wb").write(p)
    b = bytearray(open(sys.argv[3], "rb").read())
    struct.pack_into("<I", b, 0, 3)
    struct.pack_into("<f", b, 16, 100.0)
    struct.pack_into("<f", b, 32, 0.0)  # feathering_radius
    struct.pack_into("<f", b, 40, 0.0)  # blur_radius
    open(sys.argv[3], "wb").write(b)
else:
    box = [float(v) for v in sys.argv[3].split(",")]
    open(sys.argv[2], "wb").write(struct.pack("<4f2i", *box, 0, 0))
'@, (New-Object Text.UTF8Encoding($false)))

# exposure + [Ev] (dt_iop_exposure_params_t.exposure at byte 8) and a plain hard drawn mask (mask_mode ENABLED|MASK,
# opacity 100, no feathering or mask blur); the same circle at +0 and then +2 EV changes only the circle's pixels
function Set-StrongCircleEdit($Edit, [string]$Ev) {
    & $python -B $helper circle $Edit.params $Edit.blend $Ev
    if ($LASTEXITCODE -ne 0) { throw 'Cannot patch the circle edit' }
}

# The M3b shapes: MaskCurves.initPathControls of six corners (corner 3 sharp, borders 0.003/0.006) and the
# brush stroke MaskCurves.simplify + initBrushControls makes of MaskCurvesTest's L-shaped samples (hardness 1).
$path6 = '[[0.25,0.300000012,0.211666659,0.346666694,0.288333327,0.25333336,0.003,0.003,1],[0.449999988,0.219999999,0.388333321,0.211666644,0.511666596,0.228333339,0.006,0.006,1],[0.620000005,0.349999994,0.595000029,0.286666662,0.644999981,0.413333327,0.003,0.003,1],[0.600000024,0.600000024,0.600000024,0.600000024,0.600000024,0.600000024,0.006,0.006,2],[0.400000006,0.680000007,0.463333338,0.696666658,0.336666673,0.663333356,0.003,0.003,1],[0.219999999,0.5,0.24499999,0.563333333,0.194999993,0.436666638,0.006,0.006,1]]'
# (moved by (+0.2, -0.15) onto the circle's bright area: catmull-rom controls move with their corners; on the fixture's
# near-black areas +2 EV stays below the oracle's change threshold)
$brushL = '[[0.300000001,0.35,0.2333333462,0.35,0.366666672,0.35,0.05,0.05,1.0,1.0,1],[0.499999982,0.35,0.466666651,0.316666669,0.533333343,0.383333361,0.052,0.052,1.0,1.0,1],[0.500000012,0.549999988,0.500000012,0.483333266,0.500000042,0.616666651,0.051,0.051,1.0,1.0,1]]'

# Each case: the masked instance, the shape (a circle in input fractions, or path/brush points), an optional crop
# box (cx,cy,cw,ch).
$cases = @{
    'canon-cr2-masks-7894' = @(
        @{ name = 'plain'; op = 'exposure'; priority = 1; circle = '0.35,0.4,0.15'; crop = $null },
        @{ name = 'crop'; op = 'exposure'; priority = 1; circle = '0.35,0.4,0.15'; crop = '0.1,0.15,0.8,0.9' },
        @{ name = 'path'; op = 'exposure'; priority = 1; path = $path6; crop = $null },
        @{ name = 'brush'; op = 'exposure'; priority = 1; brush = $brushL; crop = $null }
    )
    'canon-cr2-masks-8136' = @(
        @{ name = 'plain'; op = 'exposure'; priority = 3; circle = '0.6,0.45,0.12'; crop = $null },
        @{ name = 'path'; op = 'exposure'; priority = 3; path = $path6; crop = $null }
    )
    'canon-cr2-sample1' = @(@{ name = 'plain'; op = 'exposure'; priority = 1; circle = '0.3,0.6,0.1'; crop = $null })
}

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)[0]
        if (-not $fixture) { throw "Unknown fixture: $id" }
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        if ($id -eq 'canon-cr2-sample1') { $xmp = Join-Path $root 'docs\sample1.cr2.xmp' }
        foreach ($case in $cases[$id]) {
            $dir = Join-Path $run "$id-$($case.name)"
            $entry = [ordered]@{ id = $id; case = $case.name }

            # 1. clean sidecar: the instance without drawn forms
            $clearWork = Join-Path $dir 'clear'
            [void](New-Item -ItemType Directory -Path $clearWork)
            $clear = New-MaskEdit $xmp $case.op $case.priority (Join-Path $dir 'clear-edit') '{"action":"clear"}'
            $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = ''; $env:DD_PROBE_WORKFLOW = $Workflow; $env:DD_PROBE_MASK_GEOMETRY = ''
            $clean = Join-Path $clearWork 'sidecar.xmp'
            try {
                Invoke-Native $probe ($resources + @($clearWork, $raw, "$Dimension", $case.op, $clear.params,
                    "mask:$($case.priority)", $clear.blend, $(if ($clear.forms) { $clear.forms } else { '-' }))) $clearWork (Join-Path $clearWork 'probe.log')
            } catch {
                # an instance without drawn forms: clearing changes nothing (dd_status 17), draw on the fixture sidecar
                if (-not (Select-String -LiteralPath (Join-Path $clearWork 'probe.log') -Pattern '^edit status=17 ' -Quiet)) { throw }
                $clean = $xmp
            }

            # 2. geometry edits, then the circle
            $work = Join-Path $dir 'engine'
            [void](New-Item -ItemType Directory -Path $work)
            $probeArgs = $resources + @($work, $raw, "$Dimension")
            if ($case.crop) {
                $cropParams = Join-Path $dir 'crop.params.bin'
                & $python -B $helper crop $cropParams $case.crop
                if ($LASTEXITCODE -ne 0) { throw 'Cannot write the crop params' }
                $probeArgs += @('crop', $cropParams, '0:on')
            }
            $spec = if ($case.path) { '{"action":"draw","shape":{"kind":"path","formid":1792700001,"name":"geometry path","points":' + $case.path + '}}' }
                elseif ($case.brush) { '{"action":"draw","shape":{"kind":"brush","formid":1792700001,"name":"geometry brush","points":' + $case.brush + '}}' }
                else { '{"action":"draw","shape":{"kind":"circle","formid":1792700001,"name":"geometry circle","points":[[' + $case.circle + ',0.0]]}}' }
            $base = New-MaskEdit $clean $case.op $case.priority (Join-Path $dir 'draw-base') $spec
            Set-StrongCircleEdit $base '0'
            $draw = New-MaskEdit $clean $case.op $case.priority (Join-Path $dir 'draw-edit') $spec
            Set-StrongCircleEdit $draw '2'
            $probeArgs += @($case.op, $base.params, "mask:$($case.priority)", $base.blend, $base.forms)
            $probeArgs += @($case.op, $draw.params, "mask:$($case.priority)", $draw.blend, $draw.forms)
            $env:DD_PROBE_SIDECAR = $clean; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_MASK_GEOMETRY = "$Grid"
            Invoke-Native $probe $probeArgs $work (Join-Path $work 'probe.log')
            $last = if ($case.crop) { 3 } else { 2 }

            # 3. oracles
            $shapeArgs = if ($case.path) { @('--path', $case.path) } elseif ($case.brush) { @('--brush', $case.brush) } else { @('--circle', $case.circle) }
            $checkArgs = @((Join-Path $work 'mask-geometry.txt'), '--xmp', $clean, '--raw', $raw) + $shapeArgs + @(
                '--before', (Join-Path $work "preview-$($last - 1).png"), '--after', (Join-Path $work "preview-$last.png"))
            if ($case.crop) { $checkArgs += @('--crop', $case.crop) }
            $report = & $python -B (Join-Path $PSScriptRoot 'check_mask_geometry.py') @checkArgs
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
if (@($results | Where-Object { -not $_.check -or -not $_.rawUnchanged }).Count) { throw 'At least one mask geometry proof failed' }
