param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Multiple module instances (darktable's "multiple instances"): per fixture, edit the base exposure instance
# (priority 0, +1 EV) and duplicate the module into one more instance at the next free priority (+2.5 EV) in a
# single native session. Each candidate must equal the opened sidecar plus exactly the requested edits (XMP
# oracle, the second edit flagged "instance"), the incremental previews must change pixels and be pixel-identical
# to desktop darktable reloading the respective candidate; an unchanged repeat and the final HQ render are checked
# as well. The 7894 fixture exercises a custom module order with pre-existing extra exposure instances.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-instances\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
        $base = New-Object byte[] 28; Set-Float $base 2 1.0
        $second = New-Object byte[] 28; Set-Float $second 2 2.5
        $f0 = Join-Path $dir 'exposure-0.bin'; [IO.File]::WriteAllBytes($f0, $base)
        $f1 = Join-Path $dir "exposure-$nextPriority.bin"; [IO.File]::WriteAllBytes($f1, $second)

        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'
        $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension",
            'exposure', $f0, '0', 'exposure', $f1, "$nextPriority")
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $entry = [ordered]@{ id = $id; workflow = $Workflow; newInstancePriority = $nextPriority }
        $baseline = Join-Path $work 'sidecar-0.xmp'

        # candidate 1: only the base instance edit
        $spec1 = Join-Path $dir 'spec1.json'
        ConvertTo-Json -InputObject @(@{ operation = 'exposure'; priority = 0; params = $f0; enabled = $true }) |
            Set-Content -LiteralPath $spec1 -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline (Join-Path $work 'sidecar-1.xmp') --edits-json $spec1 | Out-Null
        $entry.baseInstanceSidecar = $LASTEXITCODE -eq 0

        # candidate 2: base edit + the new instance
        $spec2 = Join-Path $dir 'spec2.json'
        ConvertTo-Json -InputObject @(
            @{ operation = 'exposure'; priority = 0; params = $f0; enabled = $true },
            @{ operation = 'exposure'; priority = $nextPriority; params = $f1; enabled = $true; instance = $true }
        ) | Set-Content -LiteralPath $spec2 -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline (Join-Path $work 'sidecar-2.xmp') --edits-json $spec2 | Out-Null
        $entry.newInstanceSidecar = $LASTEXITCODE -eq 0

        $entry.instanceChangesPixels = -not (Compare-Pixels (Join-Path $work 'preview-1.png') (Join-Path $work 'preview-2.png'))
        $entry.newInstanceDesktopPreview = Test-Reload (Join-Path $dir 'reload-2') $raw (Join-Path $work 'sidecar-2.xmp') (Join-Path $work 'preview-2.png') 'false'
        $entry.repeatUnchanged = Compare-Pixels (Join-Path $work 'preview-2.png') (Join-Path $work 'preview-repeat.png')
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
    throw 'At least one multi-instance proof failed'
}
