param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$Image = (Join-Path (Split-Path -Parent $PSScriptRoot) 'compatibility\local\jpeg-modules\jpeg7894.jpg'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# A JPEG opened without sidecar has no exposure, white balance or color calibration in its history. The app enables
# them with the non-raw defaults desktop darktable 5.6.2 uses (ModuleLayouts.defaultParams(op, raw = false)), then edits
# them. Each candidate must equal the opened sidecar plus exactly these edits (new modules with darktable's default
# blend), every preview must change and be pixel-identical to desktop darktable reloading the candidate.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$run = Join-Path $root ('compatibility\local\host-jpeg-modules\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function Get-Bytes([string]$Hex) {
    , [byte[]]@(for ($i = 0; $i -lt $Hex.Length; $i += 2) { [Convert]::ToByte($Hex.Substring($i, 2), 16) })
}
function Set-Float([byte[]]$Params, [int]$Offset, [single]$Value) {
    [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Offset, 4)
}
function Compare-Pixels([string]$First, [string]$Second) {
    (& (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $First -Second $Second).changedSamples -eq 0
}
function Test-Reload([string]$Dir, [string]$Source, [string]$Xmp, [string]$Render, [string]$Hq) {
    [void](New-Item -ItemType Directory -Path $Dir)
    Copy-Item -LiteralPath $Source -Destination (Join-Path $Dir (Split-Path -Leaf $Source))
    Copy-Item -LiteralPath $Xmp -Destination (Join-Path $Dir 'reload.xmp')
    $args = @((Split-Path -Leaf $Source), 'reload.xmp', 'render.png', '--width', "$Dimension", '--height', "$Dimension",
        '--hq', $Hq, '--upscale', 'false', '--apply-custom-presets', 'false', '--icc-type', 'SRGB',
        '--icc-intent', 'RELATIVE_COLORIMETRIC', '--core', '--disable-opencl', '--library', ':memory:',
        '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp', '--conf', 'opencl=false',
        '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/imageio/format/png/bpp=16')
    Invoke-Native $cli $args $Dir (Join-Path $Dir 'cli.log')
    Compare-Pixels $Render (Join-Path $Dir 'render.png')
}

# Desktop darktable 5.6.2 default_params of the modules for a JPEG (dumped from the engine, both workflows).
$exposure = Get-Bytes '00000000000000000000000000004842000080c00000000001000000'
$temperature = Get-Bytes '0000803f0000803f0000803f0000803f00000000'
$calibration = Get-Bytes ('0000803f' + '00' * 16 + '0000803f' + '00' * 16 + '0000803f' + '00' * 76 +
    '02000000020000000400000001000000fa7eaa3efa7eaa3e00589c450000803f0100000002000000')
if ($calibration.Length -ne 160 -or $calibration -isnot [byte[]]) { throw 'channelmixerrgb default size' }
$steps = @(
    @{ name = 'exposure-on'; op = 'exposure'; version = 7; params = $exposure.Clone(); new = $true },
    @{ name = 'temperature-on'; op = 'temperature'; version = 4; params = $temperature.Clone(); new = $true },
    @{ name = 'calibration-on'; op = 'channelmixerrgb'; version = 3; params = $calibration.Clone(); new = $true }
)
$edited = $exposure.Clone(); Set-Float $edited 8 1.0
$steps += @{ name = 'exposure-edit'; op = 'exposure'; version = 7; params = $edited; new = $false }
$edited = $temperature.Clone(); Set-Float $edited 0 1.2; Set-Float $edited 8 0.9
$steps += @{ name = 'temperature-edit'; op = 'temperature'; version = 4; params = $edited; new = $false }
$edited = $calibration.Clone(); Set-Float $edited 144 6500
$steps += @{ name = 'calibration-edit'; op = 'channelmixerrgb'; version = 3; params = $edited; new = $false }

$entry = [ordered]@{ image = (Split-Path -Leaf $Image); workflow = $Workflow }
$imageHash = (Get-FileHash $Image -Algorithm SHA256).Hash
try {
    $work = Join-Path $run 'engine'
    [void](New-Item -ItemType Directory -Path $work)
    $env:DD_PROBE_SIDECAR = $null; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $Image, "$Dimension")
    foreach ($step in $steps) {
        $step.file = Join-Path $run "$($step.name).bin"
        [IO.File]::WriteAllBytes($step.file, [byte[]]$step.params)
        $args += @($step.op, $step.file, $(if ($step.new) { '0:on' } else { '0' }))
    }
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    foreach ($op in 'exposure', 'temperature', 'channelmixerrgb') {
        $entry["${op}AbsentInitially"] = $baselineDoc.SelectNodes("//*[local-name()='li' and @*[local-name()='operation']='$op']").Count -eq 0
    }
    $previous = Join-Path $work 'preview-0.png'
    for ($n = 1; $n -le $steps.Count; $n++) {
        $name = $steps[$n - 1].name
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $run 'spec.json'
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            @{ operation = $steps[$i].op; priority = 0; params = $steps[$i].file; enabled = $true; new = $steps[$i].new;
                modversion = $steps[$i].version }
        })
        ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
        $entry["${name}Sidecar"] = $LASTEXITCODE -eq 0
        $current = Join-Path $work "preview-$n.png"
        # Enabling a module with neutral defaults may leave the pixels unchanged; edits must change them.
        if (-not $steps[$n - 1].new) { $entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current) }
        $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $run "reload-$n") $Image $candidate $current 'false'
        $previous = $current
    }
    $entry.repeatUnchanged = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
    $entry.desktopHq = Test-Reload (Join-Path $run 'reload-hq') $Image (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
    $entry.imageUnchanged = (Get-FileHash $Image -Algorithm SHA256).Hash -eq $imageHash
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$entry | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] } |
    ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' ')
Write-Host "Results: $run"
if (@($entry.Values | Where-Object { $_ -is [bool] -and -not $_ }).Count) { throw 'At least one JPEG module proof failed' }
