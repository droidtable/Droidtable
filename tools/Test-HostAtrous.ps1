param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# The contrast equalizer (atrous v2, 248 bytes: int octaves, float x[5][6], float y[5][6], float mix), edited the way
# the app's graph does: a desktop preset ("clarity"), a luma brush stroke, a luma threshold ramp, mix and an inner x
# knot moved on luma and its threshold curve, step by step in one native session per fixture. Each candidate must
# equal the opened sidecar plus exactly the requested atrous edits (XMP oracle with Lab blending; the first edit
# switches the module on as "new"), every incremental preview must change pixels and be pixel-identical to desktop
# darktable reloading the candidate; an unchanged repeat and the final HQ render are checked as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-atrous\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
        # atrous v2 defaults: octaves 3, x[c][k] = k/5, y = 0.5 (thresholds Lt/ct 0), mix 1; the float index of
        # x[c][k] is 1 + c*6 + k, of y[c][k] 31 + c*6 + k, of mix 61
        $p = New-Object byte[] 248
        Set-Int $p 0 3
        for ($c = 0; $c -lt 5; $c++) { for ($k = 0; $k -lt 6; $k++) {
            Set-Float $p (1 + $c * 6 + $k) ([single]($k / 5.0))
            Set-Float $p (31 + $c * 6 + $k) ([single]$(if ($c -ge 3) { 0.0 } else { 0.5 }))
        } }
        Set-Float $p 61 1
        # desktop's "clarity" preset: octaves 7, y[L] = 0.6, y[c] = 0.55, y[s] = 0
        $clarity = @(@{ i = 0; int = $true; v = 7 })
        for ($k = 0; $k -lt 6; $k++) {
            $clarity += @{ i = 31 + $k; int = $false; v = 0.6 }
            $clarity += @{ i = 37 + $k; int = $false; v = 0.55 }
            $clarity += @{ i = 43 + $k; int = $false; v = 0.0 }
        }
        $steps = @(
            @{ name = 'clarity'; sets = $clarity },
            @{ name = 'lumaBrush'; sets = @(@{ i = 32; int = $false; v = 0.7 }, @{ i = 33; int = $false; v = 0.8 }, @{ i = 34; int = $false; v = 0.7 }) },
            @{ name = 'lumaThreshold'; sets = @(for ($k = 0; $k -lt 6; $k++) { @{ i = 49 + $k; int = $false; v = 0.2 * $k / 6.0 } }) },
            @{ name = 'mix'; sets = @(@{ i = 61; int = $false; v = 1.5 }) },
            @{ name = 'xKnot'; sets = @(@{ i = 3; int = $false; v = 0.33 }, @{ i = 21; int = $false; v = 0.33 }) }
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
        foreach ($file in $files) { $args += @('atrous', $file, '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable_ext=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry = [ordered]@{ id = $id; workflow = $Workflow; editableExtBits = [uint32]$Matches[1]
            atrousCapable = ([uint32]$Matches[1] -band (1 -shl 1)) -ne 0 }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="atrous"]').Count -eq 0
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $files.Count; $n++) {
            $name = $steps[$n - 1].name
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir 'spec.json'
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = 'atrous'; priority = 0; params = $files[$i]; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = 2 }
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
    throw 'At least one contrast equalizer proof failed'
}
