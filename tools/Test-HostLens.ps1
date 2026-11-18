param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Image = (Join-Path (Split-Path -Parent $PSScriptRoot) 'docs\IMG_8136.CR2'),
    # The sidecar IMG_8136 was developed with: its history holds a lens v10 instance (Lensfun method,
    # camera "Canon EOS M5", lens "Canon EF-M 15-45mm f/3.5-6.3 IS STM").
    [string]$Sidecar = (Join-Path (Split-Path -Parent $PSScriptRoot) 'docs\IMG_8136.CR2.xmp'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Lens correction (lens v10, 356 bytes). The opened sidecar already has a lens instance, so every step edits it
# (the app's first edit also sets has_been_set, so desktop keeps the params instead of re-running autodetection):
# the autoscale is nudged, the TCA override is switched on with red/blue shifts, a manual vignette correction is
# added, and finally the method is switched to "only manual vignette". Each candidate must equal the opened sidecar
# plus exactly these edits, every preview must change and be pixel-identical to desktop darktable reloading the
# candidate, and the final HQ export as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$run = Join-Path $root ('compatibility\local\host-lens\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW') {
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

# lens v10 params of the opened fixture with the given fields changed; camera/lens strings as in the sidecar.
function New-Lens([int]$Method, [int]$Modflags, [int]$Inverse, [single]$Scale, [single]$Focal, [single]$Aperture,
    [single]$Distance, [int]$TargetGeom, [int]$TcaOverride, [single]$TcaR, [single]$TcaB, [single]$VStrength,
    [string]$Camera = 'Canon EOS M5', [string]$Lens = 'Canon EF-M 15-45mm f/3.5-6.3 IS STM') {
    $bytes = New-Object byte[] 356
    $put = { param($o, $v) [Array]::Copy([BitConverter]::GetBytes($v), 0, $bytes, $o, 4) }
    & $put 0 $Method; & $put 4 $Modflags; & $put 8 $Inverse
    & $put 12 $Scale; & $put 16 ([single]1.613); & $put 20 $Focal; & $put 24 $Aperture; & $put 28 $Distance
    & $put 32 $TargetGeom
    foreach ($s in @(@(36, $Camera), @(164, $Lens))) {
        $b = [Text.Encoding]::UTF8.GetBytes($s[1])
        [Array]::Copy($b, 0, $bytes, $s[0], [Math]::Min($b.Length, 127))
    }
    & $put 292 $TcaOverride; & $put 296 $TcaR; & $put 300 $TcaB
    & $put 304 ([single]1); & $put 308 ([single]1); & $put 312 ([single]1); & $put 316 ([single]1); & $put 320 ([single]1)
    & $put 324 0; & $put 328 ([single]1); & $put 332 1 # has_been_set: the app's first edit sets it
    & $put 336 $VStrength; & $put 340 ([single]0.5); & $put 344 ([single]0.5)
    , $bytes
}
$Image = (Resolve-Path -LiteralPath $Image).Path
if ($Sidecar) { $Sidecar = (Resolve-Path -LiteralPath $Sidecar).Path }
$steps = @(
    @{ name = 'scale'; params = (New-Lens 1 7 0 1.05 24 8 2.625 1 0 1 1 0) },
    @{ name = 'tca'; params = (New-Lens 1 7 0 1.05 24 8 2.625 1 1 1.002 0.998 0) },
    @{ name = 'vignette'; params = (New-Lens 1 7 0 1.05 24 8 2.625 1 1 1.002 0.998 0.5) },
    @{ name = 'onlyvignette'; params = (New-Lens 2 2 0 1.05 24 8 2.625 1 0 1 1 0.5) }
)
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
        $args += @('lens', $step.file, '0')
    }
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    $entry.lensInstancePresent = ($baselineDoc.SelectNodes("//*[local-name()='li' and @*[local-name()='operation']='lens']").Count -eq 1)
    $previous = Join-Path $work 'preview-0.png'
    for ($n = 1; $n -le $steps.Count; $n++) {
        $name = $steps[$n - 1].name
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $run 'spec.json'
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            @{ operation = 'lens'; priority = 0; params = $steps[$i].file; enabled = $true }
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
    throw 'At least one lens proof failed'
}
