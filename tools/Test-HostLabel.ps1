param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Instance labels (multi_name, darktable's rename action): per fixture, edit the base exposure instance, rename
# it with a second (params-equal, merged) edit, and add a labeled duplicate instance. Each candidate must equal
# the opened sidecar plus exactly the requested edits (XMP oracle, the renames flagged "name"); the label-only
# edit must not change pixels, the new instance must, and the final preview must be pixel-identical to desktop
# darktable reloading the candidate; an unchanged repeat and the HQ render are checked as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-label\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'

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

function Set-Float([byte[]]$Params, [int]$Index, [single]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Index * 4, 4)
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
    Compare-Pixels $Render (Join-Path $Dir 'render.png')
}

function Get-ExposurePriorities([string]$Xmp) {
    $text = Get-Content $Xmp -Raw
    $pris = @()
    foreach ($m in [regex]::Matches($text, '<rdf:li\b.*?/>', 'Singleline')) {
        if ($m.Value -match 'darktable:operation="exposure"') {
            if ($m.Value -match 'darktable:multi_priority="(\d+)"') { $pris += [int]$Matches[1] }
        }
    }
    if ($pris.Count -eq 0) { throw "No exposure instance in $Xmp" }
    return $pris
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
        $nextPriority = ((Get-ExposurePriorities $xmp) | Measure-Object -Maximum).Maximum + 1
        $dir = Join-Path $run $id
        $work = Join-Path $dir 'engine'
        [void](New-Item -ItemType Directory -Path $work)
        # exposure v7 params (28 bytes): black@4, EV@8, mode@12(int), ...
        $f0 = Join-Path $dir 'exposure-0.bin'
        $p0 = New-Object byte[] 28; Set-Float $p0 2 1.0; [IO.File]::WriteAllBytes($f0, $p0)
        $f1 = Join-Path $dir "exposure-$nextPriority.bin"
        $p1 = New-Object byte[] 28; Set-Float $p1 2 2.5; [IO.File]::WriteAllBytes($f1, $p1)

        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'
        $env:DD_PROBE_WORKFLOW = $Workflow
        # edit 1: base instance params; edit 2: same params + label (merged rename); edit 3: labeled new instance
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension",
            'exposure', $f0, '0',
            'exposure', $f0, '0:renamed base',
            'exposure', $f1, "${nextPriority}:second instance")
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $entry = [ordered]@{ id = $id; workflow = $Workflow; newInstancePriority = $nextPriority }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $spec = Join-Path $dir 'spec.json'
        ConvertTo-Json -InputObject @(
            @{ operation = 'exposure'; priority = 0; params = $f0; enabled = $true },
            @{ operation = 'exposure'; priority = 0; params = $f0; enabled = $true; name = 'renamed base' },
            @{ operation = 'exposure'; priority = $nextPriority; params = $f1; enabled = $true; instance = $true; name = 'second instance' }
        ) | Set-Content -LiteralPath $spec -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline (Join-Path $work 'sidecar-3.xmp') --edits-json $spec | Out-Null
        $entry.labeledSidecar = $LASTEXITCODE -eq 0

        # the label-only edit (preview 1 -> 2) changes no pixels; the new instance (2 -> 3) does
        $entry.labelChangesNoPixels = Compare-Pixels (Join-Path $work 'preview-1.png') (Join-Path $work 'preview-2.png')
        $entry.newInstanceChangesPixels = -not (Compare-Pixels (Join-Path $work 'preview-2.png') (Join-Path $work 'preview-3.png'))
        $entry.desktopPreview = Test-Reload (Join-Path $dir 'reload-3') $raw (Join-Path $work 'sidecar-3.xmp') (Join-Path $work 'preview-3.png') 'false'
        $entry.repeatUnchanged = Compare-Pixels (Join-Path $work 'preview-3.png') (Join-Path $work 'preview-repeat.png')
        $entry.desktopHq = Test-Reload (Join-Path $dir 'reload-hq') $raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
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
    throw 'At least one label proof failed'
}
