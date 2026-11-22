param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Image = (Join-Path (Split-Path -Parent $PSScriptRoot) 'compatibility\local\inputs\canon-cr2-masks-7894\IMG_7894.CR2'),
    # Optional sidecar to open the image with; without it the image opens with darktable's defaults.
    [string]$Sidecar = '',
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Rotate and perspective (ashift v5). darktable adds no ashift instance by default, so for every image the app enables
# the absent module with a new instance and no blending, then edits the rotation through every automatic cropping mode:
# largest area, original format, a negative angle and off (full margins); then the perspective part: lens shifts and
# shear in the generic lens model, and the specific lens model (focal length, crop factor, aspect adjust). The margins are the values
# desktop darktable's own crop fit computes (the golden values of AshiftGeometryTest); the app ports that fit and the
# engine only crops by what the params say. Each candidate must equal the opened sidecar plus exactly these edits, every
# preview must change and be pixel-identical to desktop darktable reloading the candidate, and the final HQ export as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$run = Join-Path $root ('compatibility\local\host-ashift\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function New-Ashift([single]$Rotation, [int]$Cropmode, [single[]]$Margins, [single]$ShiftV = 0, [single]$ShiftH = 0,
    [single]$Shear = 0, [int]$Mode = 0, [single]$FLength = 28, [single]$CropFactor = 1, [single]$Aspect = 1) {
    $bytes = New-Object byte[] 892
    $put = { param($o, $v) [Array]::Copy([BitConverter]::GetBytes($v), 0, $bytes, $o, 4) }
    & $put 0 $Rotation; & $put 4 $ShiftV; & $put 8 $ShiftH; & $put 12 $Shear
    & $put 16 $FLength; & $put 20 $CropFactor; & $put 24 ([single]100); & $put 28 $Aspect
    & $put 32 ([int]$Mode); & $put 36 ([int]$Cropmode)
    for ($i = 0; $i -lt 4; $i++) { & $put (40 + 4 * $i) ([single]$Margins[$i]) }
    , $bytes
}
$Image = (Resolve-Path -LiteralPath $Image).Path
if ($Sidecar) { $Sidecar = (Resolve-Path -LiteralPath $Sidecar).Path }
$steps = @(
    @{ name = 'largestNew'; params = (New-Ashift 3.5 1 @(0.0357606374, 0.964061081, 0.0809902549, 0.919059575)); new = $true },
    @{ name = 'originalFormat'; params = (New-Ashift 3.5 2 @(0.0583040155, 0.941695988, 0.0788149834, 0.921017051)) },
    @{ name = 'negative'; params = (New-Ashift -7 1 @(0.145276561, 0.854946494, 0.0627101064, 0.936506152)) },
    @{ name = 'off'; params = (New-Ashift 2 0 @(0, 1, 0, 1)) },
    # the perspective goldens of AshiftGeometryTest (desktop's do_crop on a 3:2 frame)
    @{ name = 'perspective'; params = (New-Ashift 2 1 @(0.1437186, 0.892524064, 0.0692048222, 0.973439574) 0.3 -0.1 0.02) },
    @{ name = 'specificLens'; params = (New-Ashift 4 1 @(0.187918231, 0.876364172, 0.087506637, 0.913635373) 0.4 0.1 0 1 50 1.5 1.2) }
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
        $args += @('ashift', $step.file, $(if ($step.new) { '0:on' } else { '0' }))
    }
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
    $baseline = Join-Path $work 'sidecar-0.xmp'
    $baselineDoc = New-Object System.Xml.XmlDocument
    $baselineDoc.Load($baseline)
    $entry.instanceAsExpected = ($baselineDoc.SelectNodes("//*[local-name()='li' and @*[local-name()='operation']='ashift']").Count -eq 0)
    $previous = Join-Path $work 'preview-0.png'
    for ($n = 1; $n -le $steps.Count; $n++) {
        $name = $steps[$n - 1].name
        $candidate = Join-Path $work "sidecar-$n.xmp"
        $spec = Join-Path $run 'spec.json'
        $edits = @(for ($i = 0; $i -lt $n; $i++) {
            $e = @{ operation = 'ashift'; priority = 0; params = $steps[$i].file; enabled = $true }
            if ($steps[$i].new) { $e.new = $true; $e.modversion = 5 }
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
    throw 'At least one ashift proof failed'
}