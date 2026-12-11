param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Filmic rgb (filmicrgb v6, 116 bytes), edited step by step in one native session per fixture as a new instance: a
# scene/look/display edit, then a reconstruction/options edit (enums, toggles, the integer iterations). Each candidate
# must equal the opened sidecar plus exactly the requested edits (XMP oracle), every incremental preview must change
# pixels and be pixel-identical to desktop darktable reloading the candidate; the unchanged repeat and the HQ render
# too. The probe reports the capability (editable_ext bit 0), the picker statistics at filmic's input
# (dd_host_pick_stats: min <= mean <= max per channel) and renders the highlight reconstruction mask
# (dd_host_render_filmic_mask: a gray image). Per fixture the module defaults under the filmic workflow
# (dd_host_module_defaults) must equal the params darktable auto-applies to a fresh import there. A short params blob
# is rejected.$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-filmicrgb\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_STATS', 'DD_PROBE_FILMIC_MASK', 'DD_PROBE_DEFAULTS_OP') {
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

        # filmicrgb v6 params (116 bytes, 29 slots: 18 floats then 11 ints), two steps from the introspection
        # defaults: scene/look/display, then reconstruction and options (enum and toggle changes)
        $p = New-Object byte[] 116
        $floats = @{ 0 = 18.45; 1 = -8.0; 2 = 4.0; 3 = 0.0; 4 = 3.0; 5 = 100.0; 6 = 100.0; 7 = 0.0; 8 = 0.0; 9 = 18.45;
            10 = 0.01517634; 11 = 100.0; 12 = 4.0; 13 = 0.01; 14 = 1.0; 15 = 0.0; 16 = 0.0; 17 = 0.2 }
        foreach ($kv in $floats.GetEnumerator()) { Set-Float $p ([int]$kv.Key) ([single]$kv.Value) }
        $ints = @{ 18 = 3; 19 = 4; 20 = 1; 21 = 0; 22 = 1; 23 = 1; 24 = 0; 25 = 0; 26 = 0; 27 = 2; 28 = 0 }
        foreach ($kv in $ints.GetEnumerator()) { Set-Int $p ([int]$kv.Key) ([int]$kv.Value) }
        $steps = @(
            @{ name = 'scene-look'; floats = @{ 1 = -9.0; 2 = 5.0; 12 = 4.4; 13 = 20.0; 14 = 1.3; 16 = 10.0; 15 = 15.0; 11 = 95.0 }; ints = @{} },
            @{ name = 'reconstruct-options'; floats = @{ 3 = -5.0; 4 = 1.0; 5 = 50.0; 17 = 0.5 };
               ints = @{ 28 = 1; 19 = 3; 18 = 1; 24 = 1; 25 = 2; 22 = 2; 23 = 0 } }
        )
        $files = @()
        foreach ($step in $steps) {
            foreach ($kv in $step.floats.GetEnumerator()) { Set-Float $p ([int]$kv.Key) ([single]$kv.Value) }
            foreach ($kv in $step.ints.GetEnumerator()) { Set-Int $p ([int]$kv.Key) ([int]$kv.Value) }
            $file = Join-Path $dir "$($step.name).bin"
            [IO.File]::WriteAllBytes($file, $p)
            $files += $file
        }
        # picker statistics at filmic's input (instance 0, central box) and the highlight mask after the edits
        $env:DD_PROBE_STATS = 'filmicrgb:0:0.4,0.4,0.6,0.6'
        $env:DD_PROBE_FILMIC_MASK = '0'
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension")
        foreach ($file in $files) { $args += @('filmicrgb', $file, '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $entry = [ordered]@{ id = $id; workflow = $Workflow }
        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry.filmicCapable = ($probeLog -match 'editable_ext=(\d+)') -and (([uint32]$Matches[1] -band 1) -ne 0)
        if ($probeLog -match '(?m)^pick-stats ([-0-9.e ]+)$') {
            $v = @($Matches[1].Trim() -split ' ' | ForEach-Object { [double]$_ })
            $ordered = $true
            for ($c = 0; $c -lt 3; $c++) { if (-not ($v[3 + $c] -le $v[$c] -and $v[$c] -le $v[6 + $c])) { $ordered = $false } }
            # a 20 % box is never a single value: min < max in every channel (the box is really sampled)
            for ($c = 0; $c -lt 3; $c++) { if (-not ($v[3 + $c] -lt $v[6 + $c])) { $ordered = $false } }
            $entry.pickStatsOrdered = $ordered -and $v[9] -gt 0
        } else { $entry.pickStatsOrdered = $false }
        $maskPng = Join-Path $work 'filmic-mask-0.png'
        $entry.highlightMaskGray = (Test-Path $maskPng) -and ((& $python -B (Join-Path $PSScriptRoot 'check_filmic_host.py') gray $maskPng) -eq 'OK')
        # the mask follows the edited reconstruct threshold (the history's value, not the module default): the same
        # edits with the threshold raised from -5 to +3 EV must mark fewer pixels (a darker mask)
        $high = [byte[]][IO.File]::ReadAllBytes($files[-1])
        Set-Float $high 3 ([single]3.0)
        $highFile = Join-Path $dir 'reconstruct-high-threshold.bin'
        [IO.File]::WriteAllBytes($highFile, $high)
        $highWork = Join-Path $dir 'engine-high-threshold'
        [void](New-Item -ItemType Directory -Path $highWork)
        $highArgs = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $highWork, $raw, "$Dimension")
        foreach ($file in $files[0..($files.Count - 2)] + $highFile) { $highArgs += @('filmicrgb', $file, '0') }
        Invoke-Native $probe $highArgs $highWork (Join-Path $highWork 'probe.log')
        $highMask = Join-Path $highWork 'filmic-mask-0.png'
        $lowMean = [double](& $python -B (Join-Path $PSScriptRoot 'check_filmic_host.py') mean $maskPng)
        $highMean = if (Test-Path $highMask) { [double](& $python -B (Join-Path $PSScriptRoot 'check_filmic_host.py') mean $highMask) } else { 1.0 }
        $entry.highlightMaskMean = @($lowMean, $highMean)
        $entry.highlightMaskFollowsThreshold = $lowMean -gt $highMean
        # the same state loaded as sidecar history (no session edits; the app's reopened session) gives the same mask:
        # the preview dev's module keeps its defaults there, so the mask must come from the synched pipe piece
        $histWork = Join-Path $dir 'engine-history'
        [void](New-Item -ItemType Directory -Path $histWork)
        $env:DD_PROBE_SIDECAR = Join-Path $work 'sidecar.xmp'
        Invoke-Native $probe @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $histWork, $raw, "$Dimension") $histWork (Join-Path $histWork 'probe.log')
        $env:DD_PROBE_SIDECAR = $xmp
        $histMask = Join-Path $histWork 'filmic-mask-0.png'
        $entry.highlightMaskFromHistory = (Test-Path $histMask) -and (Compare-Pixels $maskPng $histMask)
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="filmicrgb"]').Count -eq 0
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $files.Count; $n++) {
            $name = $steps[$n - 1].name
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir "oracle-$n.json"
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = 'filmicrgb'; priority = 0; params = $files[$i]; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = 6 }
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

        # module defaults vs desktop: darktable-cli auto-applies filmic rgb to a fresh import in the filmic workflow (the
        # RAW copied alone, so no sidecar is read); the engine's dd_host_module_defaults on another lone copy must equal it
        $dw = Join-Path $dir 'defaults'; $desk = Join-Path $dw 'desktop'; $eng = Join-Path $dw 'engine'
        [void](New-Item -ItemType Directory -Path $desk); [void](New-Item -ItemType Directory -Path (Join-Path $eng 'work'))
        $rawName = Split-Path -Leaf $raw
        Copy-Item -LiteralPath $raw -Destination (Join-Path $desk $rawName)
        Copy-Item -LiteralPath $raw -Destination (Join-Path $eng $rawName)
        $cliArgs = @($rawName, 'render.png', '--width', '256', '--height', '256', '--hq', 'false', '--apply-custom-presets', 'false',
            '--core', '--disable-opencl', '--library', ':memory:', '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp',
            '--conf', 'opencl=false', '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/darkroom/workflow=scene-referred (filmic)')
        Invoke-Native $cli $cliArgs $desk (Join-Path $desk 'cli.log')
        $applied = & $python -B (Join-Path $PSScriptRoot 'check_filmic_host.py') params (Join-Path $desk "$rawName.xmp") filmicrgb
        $env:DD_PROBE_SIDECAR = ''; $env:DD_PROBE_PREVIEW = '0'; $env:DD_PROBE_WORKFLOW = 'scene-referred (filmic)'
        $env:DD_PROBE_DEFAULTS_OP = 'filmicrgb'; $env:DD_PROBE_STATS = ''; $env:DD_PROBE_FILMIC_MASK = ''
        Invoke-Native $probe @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), (Join-Path $eng 'work'), (Join-Path $eng $rawName), "$Dimension") $eng (Join-Path $eng 'probe.log')
        $env:DD_PROBE_DEFAULTS_OP = ''
        Remove-Item -LiteralPath (Join-Path $desk $rawName), (Join-Path $eng $rawName)
        $defLog = (Get-Content (Join-Path $eng 'probe.log')) -join "`n"
        $engineHex = if ($defLog -match 'module-defaults op=filmicrgb modversion=6 size=116 hex=([0-9a-f]+)') { $Matches[1] } else { '' }
        $entry.defaultsMatchDesktop = $engineHex.Length -eq 232 -and $engineHex -eq $applied
        if ($id -eq 'canon-cr2-sample1') {
            $short = Join-Path $run "$id-short.bin"
            [IO.File]::WriteAllBytes($short, (New-Object byte[] 112))
            $w = Join-Path $run "$id-reject"; [void](New-Item -ItemType Directory -Path $w)
            $r = Invoke-NativeExpectFail $probe @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $w, $raw, "$Dimension", 'filmicrgb', $short, '0') $w (Join-Path $w 'probe.log')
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
    throw 'At least one filmicrgb proof failed'
}
