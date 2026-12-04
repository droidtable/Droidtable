param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136', 'canon-cr2-sample1'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Mask edits (Roadmap_mask.md M2): per fixture, one probe run per edit step on a masked module instance
# (draw a shape, union a second shape, invert, parametric-only, clear). Each candidate must equal the
# opened sidecar plus exactly that one mask edit (XMP oracle with blend + masks_tlv), the preview must
# change, and the candidate must be pixel-identical to desktop darktable reloading it. A sequence run
# applies five mask edits in one session (draw, union, invert, parametric, clear) and is proven by a
# desktop reload of the final sidecar. Rejection runs must fail closed: forms without blend, forms
# without the group, a short blend blob, a clear with mask_id set, and a mask edit on a module without
# blending support (flip). The RAW and the opened sidecar stay untouched.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-masks\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW') {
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

# Like Invoke-Native but expects a non-zero exit; returns the exit code and the log text.
function Invoke-NativeExpectFail([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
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
        $text = $out.Result + "`n" + $err.Result
        [IO.File]::WriteAllText($Log, $text)
        return @{ code = $p.ExitCode; log = $text }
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

# Builds params/blend/forms files for one mask edit; returns the parsed JSON summary.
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

# One accepted mask-edit step: run the probe with the single edit, then verify oracle, pixels, reload.
function Test-MaskStep([System.Collections.IDictionary]$Fixture, [string]$Id, [string]$StepName, [string]$Operation, [int]$Priority,
                       [string]$SpecJson, [bool]$ExpectPixelChange, [System.Collections.IDictionary]$Entry) {
    $dir = Join-Path $run "$Id-$StepName"
    $work = Join-Path $dir 'engine'
    [void](New-Item -ItemType Directory -Path $work)
    $prefix = Join-Path $dir 'edit'
    $edit = New-MaskEdit $Fixture.xmp $Operation $Priority $prefix $SpecJson
    $formsArg = if ($edit.forms) { $edit.forms } else { '-' }
    $env:DD_PROBE_SIDECAR = $Fixture.xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work,
        $Fixture.raw, "$Dimension", $Operation, $edit.params, "mask:$Priority", $edit.blend, $formsArg)
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

    $spec = Join-Path $dir 'oracle.json'
    $oracleEdit = @{ operation = $Operation; priority = $Priority; params = $edit.params; enabled = $true; blend = $edit.blend }
    if ($edit.forms) { $oracleEdit.masks_tlv = $edit.forms }
    ConvertTo-Json -InputObject @($oracleEdit) | Set-Content -LiteralPath $spec -Encoding UTF8
    $entryKey = $StepName
    $Entry["${entryKey}Oracle"] = Test-Oracle (Join-Path $work 'sidecar-0.xmp') (Join-Path $work 'sidecar-1.xmp') $spec
    $Entry["${entryKey}ChangesPixels"] = (Compare-Pixels (Join-Path $work 'preview-0.png') (Join-Path $work 'preview-1.png')) -ne $ExpectPixelChange
    $Entry["${entryKey}DesktopPreview"] = Test-Reload (Join-Path $dir 'reload') $Fixture.raw (Join-Path $work 'sidecar-1.xmp') (Join-Path $work 'preview-1.png') 'false'
    $Entry["${entryKey}RepeatUnchanged"] = Compare-Pixels (Join-Path $work 'preview-1.png') (Join-Path $work 'preview-repeat.png')
    $Entry["${entryKey}DesktopHq"] = Test-Reload (Join-Path $dir 'reload-hq') $Fixture.raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
}

# One rejected mask edit: the probe must fail and say why.
function Test-MaskReject([System.Collections.IDictionary]$Fixture, [string]$Id, [string]$StepName, [string]$Operation, [int]$Priority,
                         [string]$SpecJson, [string]$BlendOverride, [string]$FormsOverride, [string]$ExpectMessage, [System.Collections.IDictionary]$Entry) {
    $dir = Join-Path $run "$Id-$StepName"
    $work = Join-Path $dir 'engine'
    [void](New-Item -ItemType Directory -Path $work)
    $prefix = Join-Path $dir 'edit'
    $edit = New-MaskEdit $Fixture.xmp $Operation $Priority $prefix $SpecJson
    $blendArg = if ($BlendOverride) { $BlendOverride } else { $edit.blend }
    $formsArg = if ($FormsOverride) { $FormsOverride } elseif ($edit.forms) { $edit.forms } else { '-' }
    $env:DD_PROBE_SIDECAR = $Fixture.xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work,
        $Fixture.raw, "$Dimension", $Operation, $edit.params, "mask:$Priority", $blendArg, $formsArg)
    $r = Invoke-NativeExpectFail $probe $args $work (Join-Path $work 'probe.log')
    $Entry["${StepName}Rejected"] = ($r.code -ne 0) -and ($r.log -match [regex]::Escape($ExpectMessage))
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
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) { throw "Fixture hash mismatch: $id" }
        $xmpHash = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant()
        $fx = @{ id = $id; raw = $raw; xmp = $xmp }
        $entry = [ordered]@{ id = $id; workflow = $Workflow }

        if ($id -eq 'canon-cr2-masks-7894') {
            # exposure priority 1 carries the drawn group 1792591814
            Test-MaskStep $fx $id 'draw-circle' 'exposure' 1 '{"action":"draw","shape":{"kind":"circle","formid":1792600001,"name":"circle 9","points":[[0.5,0.5,0.2,0.01]],"union":true}}' $true $entry
            Test-MaskStep $fx $id 'union-ellipse' 'exposure' 1 '{"action":"draw","shape":{"kind":"ellipse","formid":1792600002,"name":"ellipse 9","points":[[0.3,0.6,0.15,0.1,30.0,0.02,0]],"union":true}}' $true $entry
            Test-MaskStep $fx $id 'invert' 'exposure' 1 '{"action":"invert"}' $true $entry
            Test-MaskStep $fx $id 'parametric' 'exposure' 1 '{"action":"parametric","bit":1,"opacity":50}' $true $entry
            Test-MaskStep $fx $id 'clear' 'exposure' 1 '{"action":"clear"}' $true $entry
            # the blending box (blend_gui.c): blend mode, reverse order and fulcrum on a masked scene-RGB instance,
            # and a blend mode on an instance without a mask ("uniformly", mask_mode DISABLED -> ENABLED)
            Test-MaskStep $fx $id 'blend-multiply' 'exposure' 1 '{"action":"blend","mode":4}' $true $entry
            Test-MaskStep $fx $id 'blend-reverse-subtract-fulcrum' 'exposure' 1 '{"action":"blend","mode":7,"reverse":true,"parameter":1.0}' $true $entry
            Test-MaskStep $fx $id 'blend-uniform-multiply' 'exposure' 0 '{"action":"blend","mode":4}' $true $entry
            # rejection probes (fail closed)
            Test-MaskReject $fx $id 'reject-no-group' 'exposure' 1 '{"action":"draw","drop_group":true,"shape":{"kind":"circle","formid":1792600003,"name":"circle 10","points":[[0.5,0.5,0.2,0.01]]}}' $null $null 'Drawn mask requires its group form in the form list' $entry
            Test-MaskReject $fx $id 'reject-clear-keeps-id' 'exposure' 1 '{"action":"clear","keep_id":true}' $null $null 'Drawn mask requires its group form in the form list' $entry
            Test-MaskReject $fx $id 'reject-forms-without-blend' 'exposure' 1 '{"action":"draw","shape":{"kind":"circle","formid":1792600004,"name":"circle 11","points":[[0.5,0.5,0.2,0.01]]}}' '-' $null 'Mask forms require blend params' $entry
            $shortBlend = Join-Path $run "$id-reject-short-blend.blend"
            [IO.File]::WriteAllBytes($shortBlend, (New-Object byte[] 100))
            Test-MaskReject $fx $id 'reject-short-blend' 'exposure' 1 '{"action":"draw","shape":{"kind":"circle","formid":1792600005,"name":"circle 12","points":[[0.5,0.5,0.2,0.01]]}}' $shortBlend $null 'Blend params must be 420 bytes' $entry
            # flip does not support blending
            Test-MaskReject $fx $id 'reject-no-blending-support' 'flip' 0 '{"action":"invert"}' $null '-' 'does not support blending or masks' $entry

            # sequence: five mask edits in one session; no oracle (one masks-edit per save), proven by reload
            $seqDir = Join-Path $run "$id-sequence"
            $seqWork = Join-Path $seqDir 'engine'
            [void](New-Item -ItemType Directory -Path $seqWork)
            $seqArgs = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $seqWork, $raw, "$Dimension")
            $seqSpecs = @(
                '{"action":"draw","shape":{"kind":"circle","formid":1792600011,"name":"circle s1","points":[[0.5,0.5,0.2,0.01]]}}',
                '{"action":"draw","shape":{"kind":"ellipse","formid":1792600012,"name":"ellipse s1","points":[[0.3,0.6,0.15,0.1,30.0,0.02,0]],"union":true}}',
                '{"action":"invert"}',
                '{"action":"parametric","bit":1,"opacity":50}',
                '{"action":"clear"}'
            )
            $n = 0
            foreach ($s in $seqSpecs) {
                $n++
                $p = Join-Path $seqDir "edit$n"
                $e = New-MaskEdit $xmp 'exposure' 1 $p $s
                $seqArgs += @('exposure', $e.params, 'mask:1', $e.blend, $(if ($e.forms) { $e.forms } else { '-' }))
            }
            $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
            Invoke-Native $probe $seqArgs $seqWork (Join-Path $seqWork 'probe.log')
            & $python -B -c "import sys; sys.path.insert(0, sys.argv[1]); import compare_xmp_semantics as cx; cx.canonical_xmp(sys.argv[2])" $PSScriptRoot (Join-Path $seqWork 'sidecar-5.xmp')
            $entry.sequenceSidecarParses = $LASTEXITCODE -eq 0
            $entry.sequenceDrawChangesPixels = -not (Compare-Pixels (Join-Path $seqWork 'preview-0.png') (Join-Path $seqWork 'preview-1.png'))
            $entry.sequenceClearChangesPixels = -not (Compare-Pixels (Join-Path $seqWork 'preview-4.png') (Join-Path $seqWork 'preview-5.png'))
            $entry.sequenceDesktopPreview = Test-Reload (Join-Path $seqDir 'reload') $raw (Join-Path $seqWork 'sidecar-5.xmp') (Join-Path $seqWork 'preview-5.png') 'false'
        }

        if ($id -eq 'canon-cr2-masks-8136') {
            # exposure priority 3 carries the drawn group 1792589820 (gradient + circle)
            Test-MaskStep $fx $id 'draw-brush' 'exposure' 3 '{"action":"draw","shape":{"kind":"brush","formid":1792600021,"name":"brush 9","points":[[0.2,0.2,0.2,0.2,0.2,0.2,0.05,0.05,1.0,0.6,1],[0.8,0.8,0.8,0.8,0.8,0.8,0.05,0.05,1.0,0.6,1]],"union":true}}' $true $entry
            Test-MaskStep $fx $id 'draw-gradient' 'exposure' 3 '{"action":"draw","shape":{"kind":"gradient","formid":1792600022,"name":"gradient 9","points":[[0.5,0.1,90.0,0.5,0.0,0.0,1]],"union":true}}' $true $entry
            Test-MaskStep $fx $id 'parametric' 'exposure' 3 '{"action":"parametric","bit":4,"opacity":50}' $true $entry
            # blend modes: a chromaticity/lightness mode on a masked instance, a Lab mode on unmasked local contrast
            Test-MaskStep $fx $id 'blend-lightness' 'exposure' 3 '{"action":"blend","mode":16}' $true $entry
            Test-MaskStep $fx $id 'blend-lab-overlay' 'bilat' 0 '{"action":"blend","mode":10}' $true $entry
        }

        if ($id -eq 'canon-cr2-sample1') {
            # toneequal priority 0 carries the drawn group 1794407226 (circle)
            Test-MaskStep $fx $id 'draw-path' 'toneequal' 0 '{"action":"draw","shape":{"kind":"path","formid":1792600031,"name":"path 9","points":[[0.2,0.2,0.2,0.1,0.3,0.2,0.05,0.05,1],[0.5,0.8,0.4,0.9,0.6,0.9,0.05,0.05,1],[0.8,0.2,0.9,0.1,0.7,0.3,0.05,0.05,1]],"union":true}}' $true $entry
            # exposure priority 1 is parametric-only (mask_id 0): drawing creates a new group
            Test-MaskStep $fx $id 'draw-new-group' 'exposure' 1 '{"action":"draw","shape":{"kind":"circle","formid":1792600032,"name":"circle 9","points":[[0.6,0.4,0.25,0.02]]}}' $true $entry
        }

        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $xmpHash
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
    throw 'At least one mask proof failed'
}
