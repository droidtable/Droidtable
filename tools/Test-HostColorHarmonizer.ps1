param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# The colorharmonizer v1 parameters (60 bytes: rule enum, anchor hue, pull strength, neutral protection,
# pull width, 4 custom node hues, node count, 4 node saturations, smoothing), edited step by step in one
# native session per fixture. Each candidate must equal the opened sidecar plus exactly the requested
# colorharmonizer edits (XMP oracle; the first edit switches the module on as "new"), every incremental
# preview must change pixels and be pixel-identical to desktop darktable reloading the candidate; an
# unchanged repeat and the final HQ render are checked as well. A separate probe run with DD_PROBE_HUE_BOX
# proves dd_host_hue_auto: the picked mean hue is reported in [0,1) and is deterministic across runs.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-colorharmonizer\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_HUE_BOX') {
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
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) {
            throw "Fixture hash mismatch: $id"
        }
        $dir = Join-Path $run $id
        $work = Join-Path $dir 'engine'
        [void](New-Item -ItemType Directory -Path $work)
        # colorharmonizer v1 defaults (60 bytes): rule complementary (3), anchor 0.1, pull 0,
        # protection 0.5, width 1, custom hues 0, 4 nodes, node saturations 1, smoothing 0
        $p = New-Object byte[] 60
        Set-Int $p 0 3; Set-Float $p 1 ([single]0.1); Set-Float $p 2 0; Set-Float $p 3 ([single]0.5)
        Set-Float $p 4 1; Set-Int $p 9 4
        foreach ($i in 10..13) { Set-Float $p $i 1 }
        # pull first: with pull strength 0 the anchor hue alone changes no pixels, so the anchor
        # step must come after a non-zero pull strength to prove a pixel change
        $steps = @(
            @{ name = 'rule'; sets = @(@{ i = 0; int = $true; v = 6 }) },                       # triad
            @{ name = 'pull'; sets = @(@{ i = 2; int = $false; v = 0.8 }) },
            @{ name = 'anchor'; sets = @(@{ i = 1; int = $false; v = 0.825 }) },                 # UCS fraction of RYB red
            @{ name = 'widthProtection'; sets = @(@{ i = 4; int = $false; v = 2.5 }, @{ i = 3; int = $false; v = 0.1 }) },
            @{ name = 'custom'; sets = @(@{ i = 0; int = $true; v = 9 }, @{ i = 9; int = $true; v = 3 },
                                          @{ i = 5; int = $false; v = 0.1 }, @{ i = 6; int = $false; v = 0.4 },
                                          @{ i = 7; int = $false; v = 0.7 }) },
            @{ name = 'saturationSmoothing'; sets = @(@{ i = 10; int = $false; v = 1.5 }, @{ i = 14; int = $false; v = 1.0 }) }
        )
        $files = @()
        foreach ($step in $steps) {
            foreach ($s in $step.sets) {
                if ($s.int) { Set-Int $p $s.i ([int]$s.v) } else { Set-Float $p $s.i ([single]$s.v) }
            }
            $file = Join-Path $dir "$($step.name).bin"
            [IO.File]::WriteAllBytes($file, $p)
            $files += $file
        }
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'
        $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension")
        foreach ($file in $files) { $args += @('colorharmonizer', $file, '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry = [ordered]@{ id = $id; workflow = $Workflow; editableBits = [int]$Matches[1]
            colorHarmonizerCapable = ([int]$Matches[1] -band (1 -shl 24)) -ne 0 }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="colorharmonizer"]').Count -eq 0
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $files.Count; $n++) {
            $name = $steps[$n - 1].name
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir 'spec.json'
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = 'colorharmonizer'; priority = 0; params = $files[$i]; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = 1 }
            })
            ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
            & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
            $entry["${name}Sidecar"] = $LASTEXITCODE -eq 0
            $current = Join-Path $work "preview-$n.png"
            $entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current)
            $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $dir "reload-$n") $raw $candidate $current 'false'
            $previous = $current
        }
        $entry.repeatUnchanged = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
        $entry.desktopHq = Test-Reload (Join-Path $dir 'reload-hq') $raw (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.xmpSha256

        # dd_host_hue_auto: pick the mean hue of the central box; must be in [0,1) and deterministic
        # (each probe run needs a fresh workspace: dd_host_initialize refuses an existing config dir)
        $env:DD_PROBE_PREVIEW = ''
        $env:DD_PROBE_HUE_BOX = '0.25,0.25,0.75,0.75'
        $hueLogs = @()
        foreach ($runName in @('engine-hue1', 'engine-hue2')) {
            $hueWork = Join-Path $dir $runName
            [void](New-Item -ItemType Directory -Path $hueWork)
            $hueArgs = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $hueWork, $raw, "$Dimension")
            Invoke-Native $probe $hueArgs $hueWork (Join-Path $hueWork 'probe.log')
            $hueLogs += Join-Path $hueWork 'probe.log'
        }
        $env:DD_PROBE_HUE_BOX = ''
        $hues = @()
        foreach ($log in $hueLogs) {
            $text = (Get-Content $log) -join "`n"
            if (-not ($text -match 'hue-auto value=([0-9.]+)')) { throw "The probe did not report the hue: $log" }
            $hues += [double]$Matches[1]
        }
        $entry.hueAutoInRange = ($hues[0] -ge 0.0 -and $hues[0] -lt 1.0)
        $entry.hueAutoDeterministic = ([Math]::Abs($hues[0] - $hues[1]) -lt 1e-6)
        $entry.hueAutoValue = $hues[0]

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
    throw 'At least one color harmonizer proof failed'
}
