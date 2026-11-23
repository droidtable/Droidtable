param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# External raster masks (Roadmap_mask.md M6): per fixture, one probe session applies two edits: a
# rasterfile instance (v1 params: mode + path + file) pointing at a generated PFM, then a raster-mask
# blend edit on an exposure instance (mask_mode ENABLED|RASTER, raster_mask_source "rasterfile",
# instance 0, id BLEND_RASTER_ID, exposure EV +1 so the mask is visible). The rasterfile edit alone
# must leave pixels unchanged (the module is a passthrough) while appending its history row; the
# raster blend edit must change pixels exactly where the PFM is non-zero. Every candidate must equal
# the opened sidecar plus exactly the requested edits (XMP oracle) and be pixel-identical to desktop
# darktable reloading it. Rejection runs must fail closed: a short rasterfile params blob, a short
# blend blob, and a mask edit on a module without blending support (flip). The RAW and the opened
# sidecar stay untouched.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-rasterfile\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'

function Invoke-Native([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $quoted = foreach ($a in $Arguments) { '"' + (($a -replace '(\\\\*)"', '$1$1\\"') -replace '(\\\\+)$', '$1$1') + '"' }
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

# Like Invoke-Native but expects a non-zero exit; returns the exit code and the log text.
function Invoke-NativeExpectFail([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $quoted = foreach ($a in $Arguments) { '"' + (($a -replace '(\\\\*)"', '$1$1\\"') -replace '(\\\\+)$', '$1$1') + '"' }
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File; $info.Arguments = $quoted -join ' '; $info.WorkingDirectory = $Work
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $p = New-Object System.Diagnostics.Process; $p.StartInfo = $info
    try {
        [void]$p.Start()
        $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
        $p.WaitForExit()
        $text = $out.Result + "`n" + $err.Result
        [IO.File]::WriteAllText($Log, $text)
        return @{ code = $p.ExitCode; log = $text }
    } finally { $p.Dispose() }
}

function Set-Float([byte[]]$Params, [int]$Index, [single]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Index * 4, 4)
}

function Set-Int([byte[]]$Params, [int]$Index, [int]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Index * 4, 4)
}

function Set-String([byte[]]$Params, [int]$Offset, [int]$FieldSize, [string]$Value) {
    $bytes = [Text.Encoding]::UTF8.GetBytes($Value)
    if ($bytes.Length -ge $FieldSize) { throw "string too long for field: $Value" }
    [Array]::Copy($bytes, 0, $Params, $Offset, $bytes.Length)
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

# Builds params/blend files for one mask edit; returns the parsed JSON summary.
function New-MaskEdit([string]$Xmp, [string]$Operation, [int]$Priority, [string]$Prefix, [string]$SpecJson) {
    [void](New-Item -ItemType Directory -Path $Prefix -Force)
    $specPath = Join-Path $Prefix 'spec.json'
    [IO.File]::WriteAllText($specPath, $SpecJson, (New-Object Text.UTF8Encoding($false)))
    $out = & $python -B (Join-Path $PSScriptRoot 'prepare_mask_edit.py') $Xmp $Operation $Priority $Prefix --spec $specPath
    if ($LASTEXITCODE -ne 0) { throw "prepare_mask_edit failed: $out" }
    return ($out | ConvertFrom-Json)
}

function Test-Oracle([string]$Baseline, [string]$Candidate, [string]$SpecPath) {
    & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $Baseline $Candidate --edits-json $SpecPath | Out-Null
    return $LASTEXITCODE -eq 0
}

# Writes a 64x64 little-endian color PFM: left half 1.0, right half 0.0 (all channels).
function Write-RasterPfm([string]$Path) {
    & $python -B (Join-Path $PSScriptRoot 'write_raster_pfm.py') $Path 64 0.5
    if ($LASTEXITCODE -ne 0) { throw 'PFM generation failed' }
}

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        if ($fixture.Count -ne 1) { throw "Unknown fixture: $id" }
        $fixture = $fixture[0]
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        # sample1's fixture sidecar is a plain history; the docs copy of the same RAW carries the drawn masks
        if ($id -eq 'canon-cr2-sample1') { $xmp = Join-Path $root 'docs\sample1.cr2.xmp' }
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) {
            throw "Fixture hash mismatch: $id"
        }
        $xmpHash = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant()
        # exposure instance that receives the raster blend per fixture
        $exposurePriority = @{ 'canon-cr2-masks-7894' = 1; 'canon-cr2-masks-8136' = 3; 'canon-cr2-sample1' = 1 }[$id]

        $dir = Join-Path $run $id
        $work = Join-Path $dir 'engine'
        [void](New-Item -ItemType Directory -Path $work)

        # the raster PFM and the rasterfile v1 params blob (4100 bytes: mode int, path[2048], file[2048])
        $pfm = Join-Path $dir 'raster.pfm'
        Write-RasterPfm $pfm
        $rfParams = Join-Path $dir 'rasterfile.params.bin'
        $p = New-Object byte[] 4100
        Set-Int $p 0 7 # mode: all RGB channels
        Set-String $p 4 2048 $dir
        Set-String $p 2052 2048 'raster.pfm'
        [IO.File]::WriteAllBytes($rfParams, $p)

        # the raster blend edit on the exposure instance (also +1 EV so the mask is visible)
        $prefix = Join-Path $dir 'edit'
        $spec = '{"action":"raster","source":"rasterfile","instance":0,"mask_id":0,"invert":false,"set_float":[[8,1.0]]}'
        $edit = New-MaskEdit $xmp 'exposure' $exposurePriority $prefix $spec

        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work,
            $raw, "$Dimension", 'rasterfile', $rfParams, '0', 'exposure', $edit.params, "mask:$exposurePriority", $edit.blend, '-')
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $entry = [ordered]@{ id = $id; workflow = $Workflow }
        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry.rasterfileCapable = ([uint32]$Matches[1] -band (1 -shl 29)) -ne 0

        $baseline = Join-Path $work 'sidecar-0.xmp'
        # step 1: the rasterfile edit appends its row; pixels must stay unchanged (passthrough module)
        $rfSpec = Join-Path $dir 'oracle-rf.json'
        ConvertTo-Json -InputObject @(@{ operation = 'rasterfile'; priority = 0; params = $rfParams; enabled = $true; new = $true; modversion = 1 }) |
            Set-Content -LiteralPath $rfSpec -Encoding UTF8
        $entry.rasterfileOracle = Test-Oracle $baseline (Join-Path $work 'sidecar-1.xmp') $rfSpec
        $entry.rasterfilePassthrough = Compare-Pixels (Join-Path $work 'preview-0.png') (Join-Path $work 'preview-1.png')
        $entry.rasterfileDesktopPreview = Test-Reload (Join-Path $dir 'reload-1') $raw (Join-Path $work 'sidecar-1.xmp') (Join-Path $work 'preview-1.png') 'false'

        # step 2: the raster blend on exposure changes the pixels where the PFM is non-zero
        $bothSpec = Join-Path $dir 'oracle-both.json'
        ConvertTo-Json -Depth 4 -InputObject @(
            @{ operation = 'rasterfile'; priority = 0; params = $rfParams; enabled = $true; new = $true; modversion = 1 },
            @{ operation = 'exposure'; priority = $exposurePriority; params = $edit.params; enabled = $true; blend = $edit.blend }
        ) | Set-Content -LiteralPath $bothSpec -Encoding UTF8
        $entry.rasterBlendOracle = Test-Oracle $baseline (Join-Path $work 'sidecar-2.xmp') $bothSpec
        $entry.rasterBlendChangesPixels = -not (Compare-Pixels (Join-Path $work 'preview-1.png') (Join-Path $work 'preview-2.png'))
        $entry.rasterBlendDesktopPreview = Test-Reload (Join-Path $dir 'reload-2') $raw (Join-Path $work 'sidecar-2.xmp') (Join-Path $work 'preview-2.png') 'false'
        $entry.repeatUnchanged = Compare-Pixels (Join-Path $work 'preview-2.png') (Join-Path $work 'preview-repeat.png')
        $entry.desktopHq = Test-Reload (Join-Path $dir 'reload-hq') $raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $xmpHash

        # rejection probes (fail closed), one probe run each
        if ($id -eq 'canon-cr2-masks-7894') {
            $rej = Join-Path $run "$id-rejections"
            [void](New-Item -ItemType Directory -Path $rej)
            $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
            $baseArgs = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'))

            # short rasterfile params blob
            $shortParams = Join-Path $rej 'short.params.bin'
            [IO.File]::WriteAllBytes($shortParams, (New-Object byte[] 100))
            $w1 = Join-Path $rej 'short-params'; [void](New-Item -ItemType Directory -Path $w1)
            $r = Invoke-NativeExpectFail $probe ($baseArgs + @($w1, $raw, "$Dimension", 'rasterfile', $shortParams, '0')) $w1 (Join-Path $w1 'probe.log')
            $entry.rejectShortParams = ($r.code -ne 0) -and ($r.log -match [regex]::Escape('Native parameter size does not match'))

            # short blend blob on the exposure raster edit
            $shortBlend = Join-Path $rej 'short.blend.bin'
            [IO.File]::WriteAllBytes($shortBlend, (New-Object byte[] 100))
            $w2 = Join-Path $rej 'short-blend'; [void](New-Item -ItemType Directory -Path $w2)
            $r = Invoke-NativeExpectFail $probe ($baseArgs + @($w2, $raw, "$Dimension", 'exposure', $edit.params, 'mask:1', $shortBlend, '-')) $w2 (Join-Path $w2 'probe.log')
            $entry.rejectShortBlend = ($r.code -ne 0) -and ($r.log -match [regex]::Escape('Blend params must be 420 bytes'))

            # mask edit on a module without blending support
            $flipEdit = New-MaskEdit $xmp 'flip' 0 (Join-Path $rej 'flip-edit') '{"action":"invert"}'
            $w3 = Join-Path $rej 'no-blending'; [void](New-Item -ItemType Directory -Path $w3)
            $r = Invoke-NativeExpectFail $probe ($baseArgs + @($w3, $raw, "$Dimension", 'flip', $flipEdit.params, 'mask:0', $flipEdit.blend, '-')) $w3 (Join-Path $w3 'probe.log')
            $entry.rejectNoBlendingSupport = ($r.code -ne 0) -and ($r.log -match [regex]::Escape('does not support blending or masks'))
        }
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
    throw 'At least one rasterfile proof failed'
}
