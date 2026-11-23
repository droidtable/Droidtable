param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# AgX (agx v7, 144 bytes), edited step by step in one native session per fixture: a curve/look/range edit on the
# scene-referred defaults (a new instance on sample1, the existing auto-applied one on the AgX fixtures), then a
# primaries edit (working profile base, red rotation, reverse all, auto gamma). Each candidate must equal the opened
# sidecar plus exactly the requested edits (XMP oracle), every incremental preview must change pixels and be
# pixel-identical to desktop darktable reloading the candidate; an unchanged repeat and the final HQ render are checked
# too. The probe also reports capability bit 31, the AgX picker statistics (dd_host_agx_pick: min <= max, a positive
# luminance) and the effective exposure (dd_host_effective_exposure). A short params blob must be rejected.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-agx\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_AGX_BOX') {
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

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        if ($fixture.Count -ne 1) { throw "Unknown fixture: $id" }
        $fixture = $fixture[0]
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        if ($id -eq 'canon-cr2-sample1') { $xmp = Join-Path $root 'docs\sample1.cr2.xmp' }
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) {
            throw "Fixture hash mismatch: $id"
        }
        $xmpHash = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant()
        $dir = Join-Path $run $id
        $work = Join-Path $dir 'engine'
        [void](New-Item -ItemType Directory -Path $work)

        # agx v7 params (144 bytes, 36 four-byte slots), two steps on the scene-referred defaults: a curve/look/range
        # edit, then a primaries edit (base primaries, a rotation, reverse all) with auto gamma
        $p = New-Object byte[] 144
        $defaults = @{ 1 = 1.0; 2 = 1.0; 3 = 1.0; 4 = 0.6; 5 = -10.0; 6 = 6.5; 7 = 0.1; 8 = (10.0 / 16.5); 9 = 0.18; 10 = 3.0;
            13 = 1.5; 14 = 3.3; 15 = 2.2; 18 = 1.0; 21 = 0.29462451; 22 = 0.03540329; 23 = 0.25861925; 24 = -0.02108586;
            25 = 0.14641371; 26 = -0.06305724; 27 = 1.0; 28 = 0.0; 29 = 0.290776401758; 30 = 0.03540329; 31 = 0.263155400753;
            32 = -0.02108586; 33 = 0.045810721815; 34 = -0.06305724 }
        foreach ($kv in $defaults.GetEnumerator()) { Set-Float $p ([int]$kv.Key) ([single]$kv.Value) }
        Set-Int $p 19 2
        $steps = @(
            @{ name = 'curve-look'; floats = @{ 5 = -8.0; 8 = (8.0 / 14.5); 10 = 2.5; 13 = 2.0; 3 = 1.2; 0 = 0.05 }; ints = @{} },
            @{ name = 'primaries'; floats = @{ 22 = 0.1; 15 = 3.42 }; ints = @{ 19 = 1; 35 = 1; 16 = 1 } }
        )
        $files = @()
        foreach ($step in $steps) {
            foreach ($kv in $step.floats.GetEnumerator()) { Set-Float $p ([int]$kv.Key) ([single]$kv.Value) }
            foreach ($kv in $step.ints.GetEnumerator()) { Set-Int $p ([int]$kv.Key) ([int]$kv.Value) }
            $file = Join-Path $dir "$($step.name).bin"
            [IO.File]::WriteAllBytes($file, $p)
            $files += $file
        }
        # the pickers' statistics and "read exposure" on the opened image (agx instance 0, a central box)
        $hasAgx = $id -ne 'canon-cr2-sample1'
        $env:DD_PROBE_AGX_BOX = if ($hasAgx) { '0.4,0.4,0.6,0.6' } else { '' }
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension")
        foreach ($file in $files) { $args += @('agx', $file, '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $entry = [ordered]@{ id = $id; workflow = $Workflow }
        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry.agxCapable = ([uint32]$Matches[1] -band [uint32]2147483648) -ne 0
        if (-not $hasAgx) { }
        elseif ($probeLog -match 'agx-pick min=(\S+) max=(\S+) luminance=(\S+)') {
            $min = [double]$Matches[1]; $max = [double]$Matches[2]; $lum = [double]$Matches[3]
            $entry.agxPickMin = $min; $entry.agxPickMax = $max; $entry.agxPickLuminance = $lum
            $entry.agxPickOrdered = ($min -le $max) -and ($lum -gt 0) -and ($lum -le $max * 1.5)
        } else { $entry.agxPickOrdered = $false }
        if ($hasAgx) {
            # both AgX fixtures: the unmasked base exposure instance is the scene-referred default +0.7 EV with bias
            # compensation, and the camera's exposure bias is 0 EV (exiv2), so desktop's effective exposure is 0.7
            $entry.effectiveExposureIsDesktops = ($probeLog -match 'effective-exposure value=(\S+)') -and [Math]::Abs([double]$Matches[1] - 0.7) -lt 1e-6
        }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="agx"]').Count -eq 0
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $files.Count; $n++) {
            $name = $steps[$n - 1].name
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir "oracle-$n.json"
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = 'agx'; priority = 0; params = $files[$i]; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = 7 }
            })
            ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
            & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
            $entry["${name}Oracle"] = $LASTEXITCODE -eq 0
            $current = Join-Path $work "preview-$n.png"
            $entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current)
            $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $dir "reload-$n") $raw $candidate $current 'false'
            $previous = $current
        }
        $entry.repeatUnchanged = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
        $entry.desktopHq = Test-Reload (Join-Path $dir 'reload-hq') $raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $xmpHash

        # rejection probe: a short params blob must fail closed
        if ($id -eq 'canon-cr2-sample1') {
            $short = Join-Path $run "$id-short.bin"
            [IO.File]::WriteAllBytes($short, (New-Object byte[] 140))
            $w = Join-Path $run "$id-reject"; [void](New-Item -ItemType Directory -Path $w)
            $r = Invoke-NativeExpectFail $probe @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $w, $raw, "$Dimension", 'agx', $short, '0') $w (Join-Path $w 'probe.log')
            $entry.rejectShortParams = ($r.code -ne 0) -and ($r.log -match [regex]::Escape('Native parameter size does not match'))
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
    throw 'At least one agx proof failed'
}
