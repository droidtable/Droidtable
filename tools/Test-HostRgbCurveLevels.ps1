param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# RGB curve (rgbcurve v1, 516 bytes) and RGB levels (rgblevels v1, 44 bytes), edited like the app's cards, one module per
# native session and fixture. Each phase first measures dd_host_pick_stats at the module's input (protocol 24: 30 values)
# like the app's pickers do before the module is in the history, checks the new values' self-consistency, then applies
# the app-like steps: rgb curve a linked S curve (monotonic), "create curve" (positive) from a picked box, independent
# channels (G and B copied from R like gui_changed, then G and B edited), "compensate middle gray" (nodes moved into Lab L),
# linked again with "norm RGB" and "none" preservation, cubic and centripetal splines, and a node edit after the type
# change (darktable's reload keeps the init spline there: recorded, and the reopened state must match darktable-cli);
# rgb levels "auto" from the whole image (luminance norm), a gray drag, independent channels, the gray picker with
# "max RGB", and "none". Every candidate must equal the opened sidecar plus exactly the requested edits (XMP oracle
# with RGB blending; the first edit switches the module on as "new"), every incremental preview must change pixels and be pixel-identical to desktop
# darktable reloading the candidate; an unchanged repeat, the final HQ render and the reopened saved state (the sidecar
# as history, the app's next session) against darktable-cli are checked as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-rgbcurve-levels\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_STATS') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
$resources = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'))

function Invoke-Native([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $quoted = foreach ($a in $Arguments) { '"' + (($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File; $info.Arguments = $quoted -join ' '; $info.WorkingDirectory = $Work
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

function Set-Float([byte[]]$Params, [int]$Offset, [single]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Offset, 4)
}

function Set-Int([byte[]]$Params, [int]$Offset, [int]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Offset, 4)
}

function Compare-Pixels([string]$First, [string]$Second) {
    (& (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $First -Second $Second).changedSamples -eq 0
}

function Test-Reload([string]$Dir, [string]$Raw, [string]$Xmp, [string]$Render, [string]$Hq) {
    [void](New-Item -ItemType Directory -Path $Dir)
    Copy-Item -LiteralPath $Raw -Destination (Join-Path $Dir (Split-Path -Leaf $Raw))
    Copy-Item -LiteralPath $Xmp -Destination (Join-Path $Dir 'reload.xmp')
    $args = @((Split-Path -Leaf $Raw), 'reload.xmp', 'render.png', '--width', "$Dimension", '--height', "$Dimension",
        '--hq', $Hq, '--upscale', 'false', '--apply-custom-presets', 'false', '--icc-type', 'SRGB',
        '--icc-intent', 'RELATIVE_COLORIMETRIC', '--core', '--disable-opencl', '--library', ':memory:',
        '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp', '--conf', 'opencl=false',
        '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/imageio/format/png/bpp=16')
    Invoke-Native $cli $args $Dir (Join-Path $Dir 'cli.log')
    Remove-Item -LiteralPath (Join-Path $Dir (Split-Path -Leaf $Raw))
    Compare-Pixels $Render (Join-Path $Dir 'render.png')
}

# dd_host_pick_stats at [Op]'s input for [Box] on the opened sidecar (the probe without edits); 30 values or a failure
function Get-PickStats([string]$Dir, [string]$Raw, [string]$Op, [string]$Box) {
    $w = Join-Path $Dir "stats-$Op"
    [void](New-Item -ItemType Directory -Path $w -Force)
    $env:DD_PROBE_STATS = "${Op}:0:$Box"; $env:DD_PROBE_PREVIEW = '0'
    Invoke-Native $probe ($resources + @($w, $Raw, "$Dimension")) $w (Join-Path $w 'probe.log')
    $env:DD_PROBE_STATS = ''
    $log = (Get-Content (Join-Path $w 'probe.log')) -join "`n"
    if (-not ($log -match '(?m)^pick-stats ([-0-9.e+ ]+)$')) { throw "No pick statistics for $Op; see $w\probe.log" }
    return @($Matches[1].Trim() -split ' ' | ForEach-Object { [double]$_ })
}

# the new values' consistency: the denoised mean inside min..max, max RGB's per-pixel maximum = the largest channel
# maximum, sum = 3 x average, luminance(min) <= luminance(mean) <= luminance(max), every norm's min <= max
function Test-StatsConsistent($v) {
    if ($v.Count -ne 30) { return $false }
    $ok = $true
    for ($c = 0; $c -lt 3; $c++) {
        if (-not ($v[3 + $c] -le $v[$c] -and $v[$c] -le $v[6 + $c] -and $v[3 + $c] -lt $v[6 + $c])) { $ok = $false }
        if (-not ($v[12 + $c] -le $v[15 + $c])) { $ok = $false }
    }
    $maxChannel = [Math]::Max([Math]::Max($v[15], $v[16]), $v[17])
    if ([Math]::Abs($v[21] - $maxChannel) -gt 1e-6 * [Math]::Max(1.0, $maxChannel)) { $ok = $false }
    foreach ($k in 0, 1) { if ([Math]::Abs($v[24 + $k] - 3 * $v[22 + $k]) -gt 1e-4 * [Math]::Max(1.0, $v[24 + $k])) { $ok = $false } }
    if (-not ($v[10] -le $v[9] -and $v[9] -le $v[11])) { $ok = $false }
    for ($k = 18; $k -lt 30; $k += 2) { if (-not ($v[$k] -le $v[$k + 1])) { $ok = $false } }
    return $ok
}

function Clip([double]$x) { [Math]::Min(1.0, [Math]::Max(0.0, $x)) }

# rgbcurve.c dt_ioppr_compensate_middle_grey for gray x (Lab L / 100 of Y = x), as the app computes it
function Compensate([double]$x) {
    $f = if ($x -gt 216.0 / 24389.0) { [Math]::Pow($x, 1.0 / 3.0) } else { (24389.0 / 27.0 * $x + 16.0) / 116.0 }
    return (116.0 * $f - 16.0) * 0.01
}

# the rgbcurve params as a mutable object: nodes x/y [3][20], counts, types, mode, compensate, preserve
function New-Curve {
    $c = @{ x = New-Object 'object[]' 3; y = New-Object 'object[]' 3; n = @(2, 2, 2); t = @(2, 2, 2); mode = 0; comp = 0; preserve = 1 }
    for ($ch = 0; $ch -lt 3; $ch++) {
        $c.x[$ch] = New-Object 'double[]' 20; $c.y[$ch] = New-Object 'double[]' 20
        $c.x[$ch][1] = 1.0; $c.y[$ch][1] = 1.0
    }
    return $c
}

function Set-Nodes($c, [int]$ch, [double[]]$xy) {
    for ($k = 0; $k -lt 20; $k++) { $c.x[$ch][$k] = 0.0; $c.y[$ch][$k] = 0.0 }
    for ($k = 0; $k -lt $xy.Count / 2; $k++) { $c.x[$ch][$k] = $xy[2 * $k]; $c.y[$ch][$k] = $xy[2 * $k + 1] }
    $c.n[$ch] = $xy.Count / 2
}

# rgbcurve.c _add_node
function Add-Node($c, [int]$ch, [double]$x, [double]$y) {
    $nodes = $c.n[$ch]; $sel = -1
    if ($c.x[$ch][0] -gt $x) { $sel = 0 } else { for ($k = 1; $k -lt $nodes; $k++) { if ($c.x[$ch][$k] -gt $x) { $sel = $k; break } } }
    if ($sel -eq -1) { $sel = $nodes }
    for ($i = $nodes; $i -gt $sel; $i--) { $c.x[$ch][$i] = $c.x[$ch][$i - 1]; $c.y[$ch][$i] = $c.y[$ch][$i - 1] }
    $c.x[$ch][$sel] = $x; $c.y[$ch][$sel] = $y; $c.n[$ch]++
}

function Write-Curve($c, [string]$File) {
    $p = New-Object byte[] 516
    for ($ch = 0; $ch -lt 3; $ch++) {
        for ($k = 0; $k -lt 20; $k++) { Set-Float $p ((($ch * 20 + $k) * 8)) $c.x[$ch][$k]; Set-Float $p ((($ch * 20 + $k) * 8) + 4) $c.y[$ch][$k] }
        Set-Int $p (480 + 4 * $ch) $c.n[$ch]; Set-Int $p (492 + 4 * $ch) $c.t[$ch]
    }
    Set-Int $p 504 $c.mode; Set-Int $p 508 $c.comp; Set-Int $p 512 $c.preserve
    [IO.File]::WriteAllBytes($File, $p)
}

function Write-Levels($l, [string]$File) {
    $p = New-Object byte[] 44
    Set-Int $p 0 $l.mode; Set-Int $p 4 $l.preserve
    for ($ch = 0; $ch -lt 3; $ch++) { for ($k = 0; $k -lt 3; $k++) { Set-Float $p (8 + ($ch * 3 + $k) * 4) $l.levels[$ch][$k] } }
    [IO.File]::WriteAllBytes($File, $p)
}

# One module's proof: the probe applies [Files] as one native history item each; oracle, pixel change and desktop reload
function Test-Phase([string]$Op, [int]$Modversion, [int]$Bit, $Steps, [string]$Dir, [string]$Raw, [string]$Xmp, $Entry) {
    $work = Join-Path $Dir "engine-$Op"
    [void](New-Item -ItemType Directory -Path $work)
    $env:DD_PROBE_PREVIEW = '1'
    $probeArgs = $resources + @($work, $Raw, "$Dimension")
    foreach ($s in $Steps) { $probeArgs += @($Op, $s.file, '0') }
    Invoke-Native $probe $probeArgs $work (Join-Path $work 'probe.log')
    $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
    if (-not ($probeLog -match 'editable_ext=(\d+)')) { throw 'The probe did not report the capability bits' }
    $Entry["${Op}Capable"] = ([uint32]$Matches[1] -band (1 -shl $Bit)) -ne 0
    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    $isNew = $baselineDoc.SelectNodes("//*[local-name()=`"li`" and @*[local-name()=`"operation`"]=`"$Op`"]").Count -eq 0
    $previous = Join-Path $work 'preview-0.png'
    for ($n = 1; $n -le $Steps.Count; $n++) {
        $name = "$Op-$($Steps[$n - 1].name)"
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $Dir "oracle-$Op-$n.json"
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            @{ operation = $Op; priority = 0; params = $Steps[$i].file; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = $Modversion }
        })
        ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
        $Entry["${name}Oracle"] = $LASTEXITCODE -eq 0
        $current = Join-Path $work "preview-$n.png"
        $Entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current)
        $same = Test-Reload (Join-Path $Dir "reload-$Op-$n") $Raw $candidate $current 'false'
        if ($Steps[$n - 1].reloadDiffers) {
            # darktable's own reload differs from the incremental edit here (see the step); recorded, not required
            $Entry["${name}IncrementalDiffersFromReload"] = "$(-not $same)"
        } else {
            $Entry["${name}DesktopPreview"] = $same
        }
        $previous = $current
    }
    $Entry["${Op}RepeatUnchanged"] = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
    $Entry["${Op}DesktopHq"] = Test-Reload (Join-Path $Dir "reload-$Op-hq") $Raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
    # the app reopening the saved state (the sidecar as history, no edits) previews exactly what darktable-cli reloads
    $reopen = Join-Path $Dir "reopen-$Op"
    [void](New-Item -ItemType Directory -Path $reopen)
    $env:DD_PROBE_SIDECAR = Join-Path $work "sidecar-$($Steps.Count).xmp"
    Invoke-Native $probe ($resources + @($reopen, $Raw, "$Dimension")) $reopen (Join-Path $reopen 'probe.log')
    $env:DD_PROBE_SIDECAR = $Xmp
    $Entry["${Op}ReopenMatchesDesktop"] = Compare-Pixels (Join-Path $reopen 'preview-0.png') (Join-Path (Join-Path $Dir "reload-$Op-$($Steps.Count)") 'render.png')
}

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        if ($fixture.Count -ne 1) { throw "Unknown fixture: $id" }
        $fixture = $fixture[0]
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) {
            throw "Fixture hash mismatch: $id"
        }
        $dir = Join-Path $run $id
        [void](New-Item -ItemType Directory -Path $dir)
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_WORKFLOW = $Workflow
        $entry = [ordered]@{ id = $id; workflow = $Workflow }

        # ---- rgb curve ----
        # a box without black or clipped pixels: desktop's "create curve" puts a box minimum of 0 (or maximum of 1) next
        # to the end node at the same x, a curve darktable cannot interpolate (the app warns, RgbPicks.NOTE_INVALID_CURVE)
        $cs = $null
        foreach ($box in '0.35,0.35,0.65,0.65', '0.45,0.45,0.55,0.55', '0.2,0.6,0.4,0.8', '0.6,0.2,0.8,0.4') {
            $tag = $box -replace '[,.]', '_'
            $candidate = Get-PickStats (Join-Path $dir "box-$tag") $raw 'rgbcurve' $box
            if ($candidate[10] -gt 0.0 -and $candidate[11] -lt 1.0) { $cs = $candidate; $entry.rgbcurvePickBox = $box; break }
        }
        if (-not $cs) { throw "No pick box without black or clipped pixels for $id" }
        $entry.rgbcurvePickStatsConsistent = Test-StatsConsistent $cs
        $c = New-Curve
        $steps = @()
        $add = { param($name) $f = Join-Path $dir "rgbcurve-$name.bin"; Write-Curve $c $f; $script:steps += @{ name = $name; file = $f } }
        Set-Nodes $c 0 @(0, 0, 0.25, 0.18, 0.75, 0.85, 1, 1); & $add 'linked-s-curve'
        # "create curve", positive (ctrl+drag): the R curve reset, then the box min, mean (x - 0.05, y + 0.05), max
        Set-Nodes $c 0 @(0, 0, 1, 1); $c.t[0] = 2
        Add-Node $c 0 (Clip $cs[10]) (Clip $cs[10])
        Add-Node $c 0 (Clip ($cs[9] - 0.05)) (Clip ($cs[9] + 0.05))
        Add-Node $c 0 (Clip $cs[11]) (Clip $cs[11])
        if ($c.n[0] -eq 5) { Add-Node $c 0 ($c.x[0][1] - 0.05 + ($c.x[0][3] - $c.x[0][1]) / 2) ($c.y[0][1] + 0.05 + ($c.y[0][3] - $c.y[0][1]) / 2) }
        & $add 'create-curve'
        # independent channels: G and B are untouched, so gui_changed copies R to them; then a G node and a new B node
        $c.mode = 1
        foreach ($ch in 1, 2) { $c.x[$ch] = [double[]]$c.x[0].Clone(); $c.y[$ch] = [double[]]$c.y[0].Clone(); $c.n[$ch] = $c.n[0]; $c.t[$ch] = $c.t[0] }
        $c.y[1][1] = Clip ($c.y[1][1] + 0.1)
        Set-Nodes $c 2 @(0, 0, 0.4, 0.3, 1, 1)
        & $add 'independent'
        # "compensate middle gray": every used node moved into Lab L
        $c.comp = 1
        for ($ch = 0; $ch -lt 3; $ch++) { for ($k = 0; $k -lt $c.n[$ch]; $k++) { $c.x[$ch][$k] = Compensate $c.x[$ch][$k]; $c.y[$ch][$k] = Compensate $c.y[$ch][$k] } }
        & $add 'compensate'
        $c.mode = 0; $c.preserve = 5; & $add 'linked-norm-rgb'
        $c.preserve = 0; & $add 'linked-none'
        # the interpolation method last: darktable's commit_params only switches a curve's spline when the newest history
        # item changed it (curve_changed), so a reload (dt_dev_pixelpipe_synch_all commits every item, then processes)
        # keeps the init type for a type set in an earlier item; while editing, every item is processed, like here
        $c.t = @(0, 0, 0); & $add 'cubic-spline'
        $c.t = @(1, 1, 1); & $add 'centripetal-spline'
        # a node edit after the type change: the reload keeps monotonic splines (desktop's behaviour), the incremental
        # preview the centripetal ones; the reopen check below proves the engine reloads exactly like darktable-cli
        $c.y[0][2] = Clip ($c.y[0][2] + 0.05)
        $f = Join-Path $dir 'rgbcurve-node-after-type.bin'; Write-Curve $c $f; $steps += @{ name = 'node-after-type'; file = $f; reloadDiffers = $true }
        Test-Phase 'rgbcurve' 1 7 $steps $dir $raw $xmp $entry

        # ---- rgb levels ----
        $ls = Get-PickStats $dir $raw 'rgblevels' '0,0,1,1'
        $entry.rgblevelsPickStatsConsistent = Test-StatsConsistent $ls
        $l = @{ mode = 0; preserve = 1; levels = @([double[]]@(0, 0.5, 1), [double[]]@(0, 0.5, 1), [double[]]@(0, 0.5, 1)) }
        $steps = @()
        $add = { param($name) $f = Join-Path $dir "rgblevels-$name.bin"; Write-Levels $l $f; $script:steps += @{ name = $name; file = $f } }
        # "auto" (whole image, linked, luminance): _auto_levels' extremes of the luminance norm
        $lo = Clip $ls[18]; $hi = Clip $ls[19]
        $l.levels[0] = [double[]]@($lo, (($lo + $hi) / 2), $hi); & $add 'auto'
        # a drag of the gray handle toward the shadows (within black + 0.05 .. white - 0.05)
        $l.levels[0][1] = [Math]::Max($l.levels[0][0] + 0.05, $l.levels[0][0] + 0.3 * ($l.levels[0][2] - $l.levels[0][0])); & $add 'drag-gray'
        $l.mode = 1; $l.levels[1] = [double[]]@(0.03, 0.4, 0.95); $l.levels[2] = [double[]]@(0.0, 0.55, 0.9); & $add 'independent'
        # the gray picker (the box mean of R) in the linked mode, preserve colors "max RGB"
        $l.mode = 0; $l.preserve = 2
        $mean = $ls[0]
        if ($mean -ge $l.levels[0][0] -and $mean -le $l.levels[0][2]) { $l.levels[0][1] = $mean } else { $l.levels[0][1] = ($l.levels[0][0] + $l.levels[0][2]) / 2 + 0.02 }
        & $add 'gray-pick-max-rgb'
        $l.preserve = 0; & $add 'linked-none'
        Test-Phase 'rgblevels' 1 8 $steps $dir $raw $xmp $entry

        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.xmpSha256
        $results += $entry
        Write-Host ("{0}: {1}" -f $id, (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] } |
            ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' '))
    }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$results | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
if (@($results | ForEach-Object { $_.Values | Where-Object { $_ -is [bool] -and -not $_ } }).Count) {
    throw 'At least one rgb curve / rgb levels proof failed'
}
