param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# The retouch module (retouch v3, 13260-byte params: rt_forms[300] x 44 at offset 0 plus the scalars at 13200+;
# the drawn forms and the clone/heal source live in the ordinary blend/forms payload). Per fixture: first a plain
# edit switches the module on (new history item, modversion 3, no forms yet - pixels must not change), then one
# probe run per mask step (clone, heal on a wavelet scale, blur + fill) applies enable + mask edit. Each candidate
# must equal the opened sidecar plus exactly those edits (XMP oracle with blend + masks_tlv), the mask step must
# change pixels and be pixel-identical to desktop darktable reloading the candidate; an unchanged repeat and the
# final HQ render are checked as well. The RAW and the opened sidecar stay untouched.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-retouch\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_BLENDING_OPS') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'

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

# Builds the params/blend/forms files of one retouch step; returns the parsed JSON summary.
function New-RetouchStep([string]$Prefix, [string]$SpecJson) {
    [void](New-Item -ItemType Directory -Path $Prefix -Force)
    $specPath = Join-Path $Prefix 'spec.json'
    [IO.File]::WriteAllText($specPath, $SpecJson, (New-Object Text.UTF8Encoding($false)))
    $out = & $python -B (Join-Path $PSScriptRoot 'prepare_retouch_edit.py') $Prefix --spec $specPath
    if ($LASTEXITCODE -ne 0) { throw "prepare_retouch_edit failed: $out" }
    return ($out | ConvertFrom-Json)
}

function Test-Oracle([string]$Baseline, [string]$Candidate, [string]$SpecPath) {
    & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $Baseline $Candidate --edits-json $SpecPath | Out-Null
    return $LASTEXITCODE -eq 0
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
        $entry = [ordered]@{ id = $id; workflow = $Workflow }

        # the module scalars every step shares; per-form settings go into the forms list
        $base = @{ colorspace = 4; algorithm = 2; num_scales = 0; curr_scale = 0; merge_from = 0
                   blur_type = 0; blur_radius = 10.0; fill_mode = 0; fill_color = @(0.0, 0.0, 0.0); fill_brightness = 0.0 }
        function Merge-Spec([hashtable]$B, [hashtable]$Extra) {
            $o = [ordered]@{}
            foreach ($k in $B.Keys) { $o[$k] = $B[$k] }
            foreach ($k in $Extra.Keys) { $o[$k] = $Extra[$k] }
            return $o
        }
        $enableSpec = (Merge-Spec $base @{ forms = @() }) | ConvertTo-Json -Depth 5
        $steps = @(
            @{ name = 'clone'; spec = Merge-Spec $base @{ forms = @(
                    @{ formid = 2; kind = 'circle'; name = 'circle #1'; points = @(,@(0.30, 0.30, 0.12, 0.02));
                        scale = 0; algorithm = 1; source = @(0.72, 0.62) }) } },
            @{ name = 'heal-scale'; spec = Merge-Spec $base @{ num_scales = 2; curr_scale = 1; forms = @(
                    @{ formid = 2; kind = 'circle'; name = 'circle #1'; points = @(,@(0.30, 0.30, 0.12, 0.02));
                        scale = 0; algorithm = 2; source = @(0.72, 0.62) },
                    @{ formid = 3; kind = 'ellipse'; name = 'ellipse #1'; points = @(,@(0.55, 0.55, 0.10, 0.05, 0.0, 0.02, 0));
                        scale = 1; algorithm = 2; source = @(0.20, 0.30) }) } },
            @{ name = 'blur-fill'; spec = Merge-Spec $base @{ num_scales = 2; forms = @(
                    @{ formid = 2; kind = 'circle'; name = 'circle #1'; points = @(,@(0.35, 0.35, 0.10, 0.02));
                        scale = 0; algorithm = 3; blur_type = 0; blur_radius = 25.0 },
                    @{ formid = 3; kind = 'ellipse'; name = 'ellipse #1'; points = @(,@(0.60, 0.60, 0.08, 0.04, 0.0, 0.02, 0));
                        scale = 2; algorithm = 4; fill_mode = 1; fill_color = @(0.5, 0.2, 0.1); fill_brightness = 0.3 }) } }
        )

        $enable = New-RetouchStep (Join-Path $dir 'enable') $enableSpec

        # step 1: switch the module on with no forms - a new history item (modversion 3), pixels unchanged
        $work = Join-Path $dir 'enable\engine'
        [void](New-Item -ItemType Directory -Path $work)
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
        $env:DD_PROBE_BLENDING_OPS = '1'
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work,
            $raw, "$Dimension", 'retouch', $enable.params, '0')
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry.editableBits = [uint32]$Matches[1]
        $entry.retouchCapable = ([uint32]$Matches[1] -band (1 -shl 27)) -ne 0
        $ops = Get-Content (Join-Path $work 'blending-ops.txt') -ErrorAction SilentlyContinue
        $entry.inBlendingOps = ($ops -match '(^|,)retouch(,|$)')
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="retouch"]').Count -eq 0
        $spec = Join-Path $dir 'enable-oracle.json'
        ConvertTo-Json -InputObject @(@{ operation = 'retouch'; priority = 0; params = $enable.params; enabled = $true
            new = $isNew; modversion = 3 }) | Set-Content -LiteralPath $spec -Encoding UTF8
        $entry.enableOracle = Test-Oracle $baseline (Join-Path $work 'sidecar-1.xmp') $spec
        # switching on a module the history did not contain must not change pixels; editing an
        # already-active retouch instance (the masks fixtures have one) replaces its params, so it does
        $entry.enablePixelsAsExpected = (Compare-Pixels (Join-Path $work 'preview-0.png') (Join-Path $work 'preview-1.png')) -eq $isNew
        $entry.enableDesktopPreview = Test-Reload (Join-Path $dir 'enable-reload') $raw (Join-Path $work 'sidecar-1.xmp') (Join-Path $work 'preview-1.png') 'false'

        # mask steps: one probe run each, enable + mask edit in one session
        foreach ($step in $steps) {
            $name = $step.name
            $edit = New-RetouchStep (Join-Path $dir $name) ($step.spec | ConvertTo-Json -Depth 6)
            $swork = Join-Path $dir "$name\engine"
            [void](New-Item -ItemType Directory -Path $swork)
            $env:DD_PROBE_BLENDING_OPS = ''
            $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $swork,
                $raw, "$Dimension", 'retouch', $enable.params, '0',
                'retouch', $edit.params, 'mask:0', $edit.blend, $edit.forms)
            Invoke-Native $probe $args $swork (Join-Path $swork 'probe.log')
            $spec = Join-Path $dir "$name-oracle.json"
            ConvertTo-Json -InputObject @(
                @{ operation = 'retouch'; priority = 0; params = $enable.params; enabled = $true; new = $isNew; modversion = 3 },
                @{ operation = 'retouch'; priority = 0; params = $edit.params; enabled = $true; blend = $edit.blend; masks_tlv = $edit.forms }
            ) | Set-Content -LiteralPath $spec -Encoding UTF8
            $entry["${name}Oracle"] = Test-Oracle (Join-Path $swork 'sidecar-0.xmp') (Join-Path $swork 'sidecar-2.xmp') $spec
            $entry["${name}ChangesPixels"] = -not (Compare-Pixels (Join-Path $swork 'preview-1.png') (Join-Path $swork 'preview-2.png'))
            $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $dir "$name-reload") $raw (Join-Path $swork 'sidecar-2.xmp') (Join-Path $swork 'preview-2.png') 'false'
            $entry["${name}RepeatUnchanged"] = Compare-Pixels (Join-Path $swork 'preview-2.png') (Join-Path $swork 'preview-repeat.png')
            $entry["${name}DesktopHq"] = Test-Reload (Join-Path $dir "$name-reload-hq") $raw (Join-Path $swork 'sidecar.xmp') (Join-Path $swork 'render.png') 'true'
        }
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
    throw 'At least one retouch proof failed'
}
