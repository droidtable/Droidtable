param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$Image = (Join-Path (Split-Path -Parent $PSScriptRoot) 'compatibility\local\jpeg-modules\jpeg7894.jpg'),
    # Optional sidecar to open the image with (RAW fixtures); without it the image opens with darktable's defaults.
    [string]$Sidecar = '',
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)',
    # The flip orientation of the rotate step; it must turn the image 90 degrees counter-clockwise from its opened
    # (EXIF) orientation, e.g. 5 for an upright image and 0 for a camera-rotated (EXIF 6) one.
    [int]$Rotation = 5
)

# Crop (v3): the app enables the absent crop module with a freehand box, then edits it to a fixed landscape ratio, to
# the portrait variant, and finally rotates the image (flip) and moves the crop with it like desktop. Each candidate must equal the
# opened sidecar plus exactly these edits (a new crop instance with darktable's default blend), every preview must
# change and be pixel-identical to desktop darktable reloading the candidate, and the final HQ export as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$run = Join-Path $root ('compatibility\local\host-crop\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function New-Crop([single]$Left, [single]$Top, [single]$Right, [single]$Bottom, [int]$RatioN, [int]$RatioD) {
    $bytes = New-Object byte[] 24
    $i = 0
    foreach ($v in $Left, $Top, $Right, $Bottom) { [Array]::Copy([BitConverter]::GetBytes([single]$v), 0, $bytes, $i, 4); $i += 4 }
    [Array]::Copy([BitConverter]::GetBytes([int]$RatioN), 0, $bytes, 16, 4)
    [Array]::Copy([BitConverter]::GetBytes([int]$RatioD), 0, $bytes, 20, 4)
    , $bytes
}

$steps = @(
    @{ name = 'crop-freehand'; op = 'crop'; version = 3; params = (New-Crop 0.1 0.05 0.9 0.85 0 0); new = $true },
    @{ name = 'crop-3x2'; op = 'crop'; version = 3; params = (New-Crop 0.05 0.1 0.95 0.8 3 2); new = $false },
    @{ name = 'crop-2x3'; op = 'crop'; version = 3; params = (New-Crop 0.3 0.0 0.7 1.0 3 -2); new = $false },
    @{ name = 'rotate'; op = 'flip'; version = 2; params = [BitConverter]::GetBytes([int]$Rotation); new = $false },
    # crop.c _crop_handle_flip (and CropGeometry.transform) for a CCW turn: (cy, 1 - cw, ch, 1 - cx), ratio unchanged.
    @{ name = 'rotate-crop'; op = 'crop'; version = 3; params = (New-Crop 0.0 0.3 1.0 0.7 3 -2); new = $false }
)

$entry = [ordered]@{ image = (Split-Path -Leaf $Image); sidecar = [bool]$Sidecar; workflow = $Workflow; rotation = $Rotation }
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
        $args += @($step.op, $step.file, $(if ($step.new) { '0:on' } else { '0' }))
    }
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    $entry.cropAbsentInitially = $baselineDoc.SelectNodes("//*[local-name()='li' and @*[local-name()='operation']='crop']").Count -eq 0
    $previous = Join-Path $work 'preview-0.png'
    $sizes = @(Get-Size $previous)
    for ($n = 1; $n -le $steps.Count; $n++) {
        $name = $steps[$n - 1].name
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $run 'spec.json'
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            $e = @{ operation = $steps[$i].op; priority = 0; params = $steps[$i].file; enabled = $true }
            if ($steps[$i].new) { $e.new = $true; $e.modversion = $steps[$i].version }
            $e
        })
        ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
        $entry["${name}Sidecar"] = $LASTEXITCODE -eq 0
        $current = Join-Path $work "preview-$n.png"
        $sizes += Get-Size $current
        $entry["${name}ChangesPixels"] = -not (Compare-Pixels $previous $current)
        $entry["${name}DesktopPreview"] = Test-Reload (Join-Path $run "reload-$n") $Image $candidate $current 'false'
        $previous = $current
    }
    $entry.repeatUnchanged = Compare-Pixels $previous (Join-Path $work 'preview-repeat.png')
    $entry.desktopHq = Test-Reload (Join-Path $run 'reload-hq') $Image (Join-Path $work 'sidecar.xmp') (Join-Path $work 'render.png') 'true'
    $entry.imageUnchanged = (Get-FileHash $Image -Algorithm SHA256).Hash -eq $imageHash
    if ($Sidecar) { $entry.sidecarUnchanged = (Get-FileHash $Sidecar -Algorithm SHA256).Hash -eq $sidecarHash }
    $entry.previewSizes = $sizes -join ' '
    # The transformed crop keeps the same part of the photo: the portrait crop's size, turned sideways.
    $portrait = $sizes[3] -split 'x'; $turned = $sizes[5] -split 'x'
    $entry.rotatedCropKeepsArea = [Math]::Abs([double]$portrait[0] / $portrait[1] - [double]$turned[1] / $turned[0]) -lt 0.02
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$entry | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] -and $_.Key -ne 'sidecar' } |
    ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' ')
Write-Host "  preview sizes (opened, then each edit): $($entry.previewSizes)"
Write-Host "Results: $run"
if (@($entry.GetEnumerator() | Where-Object { $_.Key -ne 'sidecar' -and $_.Value -is [bool] -and -not $_.Value }).Count) {
    throw 'At least one crop proof failed'
}
