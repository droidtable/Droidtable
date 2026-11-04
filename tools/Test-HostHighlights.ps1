param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$Image = (Join-Path (Split-Path -Parent $PSScriptRoot) 'compatibility\local\inputs\canon-cr2-masks-7894\IMG_7894.CR2'),
    # Optional sidecar to open the image with; without it the image opens with darktable's defaults.
    [string]$Sidecar = '',
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Highlight reconstruction (v4). For a RAW the default instance (inpaint opposed) is edited through every method the app
# offers: clip, LCh, color, segmentation (with recovery and strength), guided laplacians (noise, iterations, scales,
# solid color) and back to opposed, lowering the clipping threshold at each step so every method has highlights to
# reconstruct even on a photo with few clipped pixels. For a non-raw image the app enables the absent module
# in clip mode with a new instance and darktable's raw-colorspace blend default. Each candidate must equal the opened
# sidecar plus exactly these edits, every preview must change and be pixel-identical to desktop darktable reloading the
# candidate, and the final HQ export as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$run = Join-Path $root ('compatibility\local\host-highlights\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function Get-Size([string]$Png) {
    Add-Type -AssemblyName PresentationCore
    $stream = [IO.File]::OpenRead($Png)
    try {
        $d = [Windows.Media.Imaging.PngBitmapDecoder]::new($stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
            [Windows.Media.Imaging.BitmapCacheOption]::OnDemand)
        '{0}x{1}' -f $d.Frames[0].PixelWidth, $d.Frames[0].PixelHeight
    } finally { $stream.Dispose() }
}
function Compare-Pixels([string]$First, [string]$Second) {
    if ((Get-Size $First) -ne (Get-Size $Second)) { return $false }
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
    # The copied input is only needed by the reload; keeping one per step quickly fills the disk.
    Remove-Item -LiteralPath (Join-Path $Dir (Split-Path -Leaf $Source))
    Compare-Pixels $Render (Join-Path $Dir 'render.png')
}
function New-Highlights([int]$Mode, [single]$Clip, [single]$Strength = 0, [single]$Noise = 0, [int]$Iterations = 30,
    [int]$Scales = 6, [single]$Candidating = 0.4, [single]$Combine = 2, [int]$Recovery = 0, [single]$Solid = 0) {
    $bytes = New-Object byte[] 48
    $put = { param($o, $v) [Array]::Copy([BitConverter]::GetBytes($v), 0, $bytes, $o, 4) }
    & $put 0 ([int]$Mode); & $put 4 ([single]1); & $put 8 ([single]0); & $put 12 $Strength; & $put 16 $Clip
    & $put 20 $Noise; & $put 24 ([int]$Iterations); & $put 28 ([int]$Scales); & $put 32 $Candidating
    & $put 36 $Combine; & $put 40 ([int]$Recovery); & $put 44 $Solid
    , $bytes
}

$Image = (Resolve-Path -LiteralPath $Image).Path
if ($Sidecar) { $Sidecar = (Resolve-Path -LiteralPath $Sidecar).Path }
$raw = [IO.Path]::GetExtension($Image) -notin '.jpg', '.jpeg', '.png', '.tif', '.tiff'
$steps = @(if ($raw) {
    @(
        @{ name = 'clip'; params = (New-Highlights 0 0.9) },
        @{ name = 'lch'; params = (New-Highlights 1 0.8) },
        @{ name = 'color'; params = (New-Highlights 2 0.7) },
        @{ name = 'segmentation'; params = (New-Highlights 4 0.6 -Strength 0.5 -Combine 3 -Candidating 0.6 -Recovery 5) },
        @{ name = 'laplacian'; params = (New-Highlights 3 0.5 -Noise 0.1 -Iterations 8 -Scales 5 -Solid 0.2) },
        @{ name = 'opposed'; params = (New-Highlights 5 0.4) }
    )
} else {
    @(@{ name = 'clipNew'; params = (New-Highlights 0 0.8); new = $true })
})

$entry = [ordered]@{ image = (Split-Path -Leaf $Image); sidecar = [bool]$Sidecar; workflow = $Workflow }
$imageHash = (Get-FileHash $Image -Algorithm SHA256).Hash
$sidecarHash = if ($Sidecar) { (Get-FileHash $Sidecar -Algorithm SHA256).Hash } else { '' }
try {
    $work = Join-Path $run 'engine'
    [void](New-Item -ItemType Directory -Path $work)
    $env:DD_PROBE_SIDECAR = $(if ($Sidecar) { $Sidecar } else { $null })
    $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $Image, "$Dimension")
    foreach ($step in $steps) {
        $step.file = Join-Path $run "$($step.name).bin"
        [IO.File]::WriteAllBytes($step.file, [byte[]]$step.params)
        $args += @('highlights', $step.file, $(if ($step.new) { '0:on' } else { '0' }))
    }
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    $entry.instanceAsExpected = ($baselineDoc.SelectNodes("//*[local-name()='li' and @*[local-name()='operation']='highlights']").Count -gt 0) -eq $raw
    $previous = Join-Path $work 'preview-0.png'
    for ($n = 1; $n -le $steps.Count; $n++) {
        $name = $steps[$n - 1].name
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $run 'spec.json'
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            $e = @{ operation = 'highlights'; priority = 0; params = $steps[$i].file; enabled = $true }
            if ($steps[$i].new) { $e.new = $true; $e.modversion = 4 }
            $e
        })
        ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
        $entry["${name}Sidecar"] = $LASTEXITCODE -eq 0
        $current = Join-Path $work "preview-$n.png"
        $entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current)
        $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $run "reload-$n") $Image $candidate $current 'false'
        $previous = $current
    }
    $entry.repeatUnchanged = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
    $entry.desktopHq = Test-Reload (Join-Path $run 'reload-hq') $Image (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
    $entry.imageUnchanged = (Get-FileHash $Image -Algorithm SHA256).Hash -eq $imageHash
    if ($Sidecar) { $entry.sidecarUnchanged = (Get-FileHash $Sidecar -Algorithm SHA256).Hash -eq $sidecarHash }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$entry | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] -and $_.Key -ne 'sidecar' } |
    ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' ')
Write-Host "Results: $run"
if (@($entry.GetEnumerator() | Where-Object { $_.Key -ne 'sidecar' -and $_.Value -is [bool] -and -not $_.Value }).Count) {
    throw 'At least one highlights proof failed'
}