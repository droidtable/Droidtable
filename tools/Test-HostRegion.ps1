param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    # the zoomed rectangle (fractions of the preview) and the asked width: 4096 asks beyond 1:1, so it is capped there
    [string]$Region = '0.4,0.35,0.6,0.55:4096',
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)',
    # the part the app shows after a zoom or pan (desktop's anticipate_move 1.2: the inner 1/1.2 of the render)
    [double]$AnticipateMove = 1.2
)

# The zoomed view (protocol 19, dd_host_render_region), per fixture: the contrast equalizer's "clarity" preset and
# diffuse or sharpen's "sharpness | normal" preset (modules that look at a pixel's neighbourhood), each followed by a
# preview and a zoomed render of the same rectangle at 1:1 (DD_PROBE_REGION), then an unchanged repeat and a
# full-resolution preview (DD_PROBE_REGION_FULL), all in one native session. A second run renders the same previews
# without zoomed renders, a third one the zoomed render only at the end (DD_PROBE_REGION_LAST), from an empty pipe.
# Checks: the rendered rectangle holds the asked one and reports the preview size; the zoomed render changes with each
# edit and not on the repeat; the previews are pixel-identical to the run without zoomed renders (the second pipe
# leaves the preview's alone); the zoomed render after the incremental edits is pixel-identical to the fresh one (its
# cache is invalidated correctly); it lies exactly on the same crop of the full-resolution render (a 1-pixel shift
# compares clearly worse). The 1:1 zoomed render does not have to equal that crop: modules that derive values from
# their whole input or lack context at its edges (local contrast, tone equalizer, AgX, retouch, contrast equalizer,
# diffuse, ...) give a cut-out other values than the whole image, exactly like desktop's full pipe, which renders the
# visible area with the same dt_dev_pixelpipe_process call; the statistics are recorded. Times are printed.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-region\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_REGION', 'DD_PROBE_REGION_FULL', 'DD_PROBE_REGION_LAST') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
Add-Type -AssemblyName PresentationCore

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

function Compare-Png([string]$First, [string]$Second) {
    & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $First -Second $Second
}

function Read-Png([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try {
        $decoder = [Windows.Media.Imaging.PngBitmapDecoder]::new($stream,
            [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat, [Windows.Media.Imaging.BitmapCacheOption]::OnLoad)
        $decoder.Frames[0]
    } finally { $stream.Dispose() }
}

# Writes the [X], [Y], [W] x [H] crop of the 16-bit PNG [Source] to [Target].
function Save-Crop([string]$Source, [int]$X, [int]$Y, [int]$W, [int]$H, [string]$Target) {
    $frame = Read-Png $Source
    if ($frame.Format.ToString() -ne 'Rgb48') {
        $frame = [Windows.Media.Imaging.FormatConvertedBitmap]::new($frame, [Windows.Media.PixelFormats]::Rgb48, $null, 0)
    }
    $stride = $W * 6
    $pixels = New-Object byte[] ($stride * $H)
    $frame.CopyPixels([Windows.Int32Rect]::new($X, $Y, $W, $H), $pixels, $stride, 0)
    $crop = [Windows.Media.Imaging.BitmapSource]::Create($W, $H, 96, 96, [Windows.Media.PixelFormats]::Rgb48, $null, $pixels, $stride)
    $encoder = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $encoder.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($crop))
    $out = [IO.File]::Create($Target)
    try { $encoder.Save($out) } finally { $out.Dispose() }
}

function Bytes([string]$Hex) { [byte[]]($Hex -split '(..)' | Where-Object { $_ } | ForEach-Object { [Convert]::ToByte($_, 16) }) }

$results = @()
try {
    $asked = [single[]]($Region.Split(':')[0].Split(','))
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)[0]
        if (-not $fixture) { throw "Unknown fixture: $id" }
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        $dir = Join-Path $run $id
        [void](New-Item -ItemType Directory -Path $dir)
        # contrast equalizer "clarity" (atrous v2): octaves 7, x = k/5, y[L] 0.6, y[c] 0.55, y[s] 0, thresholds 0, mix 1
        $atrous = New-Object byte[] 248
        [Array]::Copy([BitConverter]::GetBytes([int]7), 0, $atrous, 0, 4)
        for ($c = 0; $c -lt 5; $c++) { for ($k = 0; $k -lt 6; $k++) {
            [Array]::Copy([BitConverter]::GetBytes([single]($k / 5.0)), 0, $atrous, 4 + ($c * 6 + $k) * 4, 4)
            $y = @(0.6, 0.55, 0.0, 0.0, 0.0)[$c]
            [Array]::Copy([BitConverter]::GetBytes([single]$y), 0, $atrous, 124 + ($c * 6 + $k) * 4, 4)
        } }
        [Array]::Copy([BitConverter]::GetBytes([single]1), 0, $atrous, 244, 4)
        $atrousFile = Join-Path $dir 'atrous.bin'; [IO.File]::WriteAllBytes($atrousFile, $atrous)
        # diffuse or sharpen "sharpness | normal" (diffuse v2, byte-identical to diffuse.c init_presets)
        $diffuseFile = Join-Path $dir 'diffuse.bin'
        [IO.File]::WriteAllBytes($diffuseFile, (Bytes '030000000000000003000000f6283c40000000000000803f0000803f0000803f0000803f00000000f4fdd43b000080be000080be5f078ebe00000000'))
        $edits = @('atrous', $atrousFile, '0', 'diffuse', $diffuseFile, '0')
        $base = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'))
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow

        # run 1: previews with zoomed renders, then the full-resolution preview
        $zoomed = Join-Path $dir 'zoomed'; [void](New-Item -ItemType Directory -Path $zoomed)
        $env:DD_PROBE_REGION = $Region; $env:DD_PROBE_REGION_FULL = '1'
        Invoke-Native $probe ($base + @($zoomed, $raw, "$Dimension") + $edits) $zoomed (Join-Path $zoomed 'probe.log')
        # run 2: the same previews without the second pipe
        $plain = Join-Path $dir 'plain'; [void](New-Item -ItemType Directory -Path $plain)
        $env:DD_PROBE_REGION = ''; $env:DD_PROBE_REGION_FULL = ''
        Invoke-Native $probe ($base + @($plain, $raw, "$Dimension") + $edits) $plain (Join-Path $plain 'probe.log')
        # run 3: the zoomed render only after all edits, from an empty pipe
        $fresh = Join-Path $dir 'fresh'; [void](New-Item -ItemType Directory -Path $fresh)
        $env:DD_PROBE_REGION = $Region; $env:DD_PROBE_REGION_LAST = '1'
        Invoke-Native $probe ($base + @($fresh, $raw, "$Dimension") + $edits) $fresh (Join-Path $fresh 'probe.log')
        $env:DD_PROBE_REGION = ''; $env:DD_PROBE_REGION_LAST = ''

        $log = Get-Content (Join-Path $zoomed 'probe.log')
        $times = [ordered]@{}
        foreach ($line in $log) { if ($line -match '^(preview|region) (\S+) ms=([\d.]+)') { $times["$($Matches[1])-$($Matches[2])"] = [double]$Matches[3] } }
        $entry = [ordered]@{ id = $id; times = $times }
        $names = @('0', '1', '2', 'repeat')
        $rects = @{}
        foreach ($n in $names) { $rects[$n] = [double[]](Get-Content (Join-Path $zoomed "region-$n.txt")) }
        $r = $rects['repeat']
        $entry.rectHoldsAsked = ($names | ForEach-Object {
            $v = $rects[$_]
            $v[0] -le $asked[0] + 1e-4 -and $v[1] -le $asked[1] + 1e-4 -and $v[2] -ge $asked[2] - 1e-4 -and $v[3] -ge $asked[3] - 1e-4
        }) -notcontains $false
        $preview = Read-Png (Join-Path $zoomed 'preview-repeat.png')
        $entry.reportsPreviewSize = [int]$r[4] -eq $preview.PixelWidth -and [int]$r[5] -eq $preview.PixelHeight
        $entry.regionChangesWithEachEdit = ((Compare-Png (Join-Path $zoomed 'region-0.png') (Join-Path $zoomed 'region-1.png')).changedSamples -gt 0) -and
            ((Compare-Png (Join-Path $zoomed 'region-1.png') (Join-Path $zoomed 'region-2.png')).changedSamples -gt 0)
        $entry.regionRepeatUnchanged = (Compare-Png (Join-Path $zoomed 'region-2.png') (Join-Path $zoomed 'region-repeat.png')).changedSamples -eq 0
        $entry.previewsUnaffected = ($names | ForEach-Object {
            (Compare-Png (Join-Path $zoomed "preview-$_.png") (Join-Path $plain "preview-$_.png")).changedSamples -eq 0
        }) -notcontains $false
        # the second pipe's cache: after the incremental edits exactly what a fresh render of the final state gives
        $entry.cachedRegionEqualsFresh = (Compare-Png (Join-Path $zoomed 'region-repeat.png') (Join-Path $fresh 'region-repeat.png')).changedSamples -eq 0
        # placement on the full-resolution render, and how far the cut-out's values are from the whole image's
        $full = Read-Png (Join-Path $zoomed 'preview-full.png')
        $regionPng = Read-Png (Join-Path $zoomed 'region-repeat.png')
        $sp = [Math]::Min([Math]::Min($Dimension / $full.PixelWidth, $Dimension / $full.PixelHeight), 1.0)
        $frameW = $r[4] / $sp; $frameH = $r[5] / $sp
        $x = [int][Math]::Round($r[0] * $frameW); $y = [int][Math]::Round($r[1] * $frameH)
        $entry.oneToOne = [Math]::Abs(($r[2] - $r[0]) * $frameW - $regionPng.PixelWidth) -lt 0.5
        # the shown part after a zoom or pan: the inner 1/AnticipateMove of the rendered region
        $mx = [int][Math]::Ceiling($regionPng.PixelWidth * (1 - 1 / $AnticipateMove) / 2)
        $my = [int][Math]::Ceiling($regionPng.PixelHeight * (1 - 1 / $AnticipateMove) / 2)
        $iw = $regionPng.PixelWidth - 2 * $mx; $ih = $regionPng.PixelHeight - 2 * $my
        $innerRegion = Join-Path $zoomed 'region-inner.png'
        Save-Crop (Join-Path $zoomed 'region-repeat.png') $mx $my $iw $ih $innerRegion
        $means = @{}
        foreach ($shift in @('0,0', '1,0', '-1,0', '0,1', '0,-1')) {
            $dx, $dy = [int[]]$shift.Split(',')
            $cropFile = Join-Path $zoomed "full-crop-$($shift.Replace(',', '_')).png"
            Save-Crop (Join-Path $zoomed 'preview-full.png') ($x + $mx + $dx) ($y + $my + $dy) $iw $ih $cropFile
            $means[$shift] = (Compare-Png $innerRegion $cropFile).meanAbsoluteError16Bit
        }
        $inner = Compare-Png $innerRegion (Join-Path $zoomed 'full-crop-0_0.png')
        $entry.innerStats = $inner
        $entry.shiftMeans = $means
        $entry.placedOnTheFullImage = ($means.Keys | Where-Object { $_ -ne '0,0' } |
            ForEach-Object { $means['0,0'] -lt 0.8 * $means[$_] }) -notcontains $false
        $entry.rawUnchanged = (Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256
        $entry.xmpUnchanged = (Get-FileHash $xmp -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.xmpSha256
        $results += $entry
        Write-Host ("{0}: {1}" -f $id, (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] } |
            ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' '))
        Write-Host ("  region {0}x{1} at 1:1; shown part vs the full image's crop: mean={2:N1} max={3} (1-px shifts: {4})" -f
            $regionPng.PixelWidth, $regionPng.PixelHeight, $inner.meanAbsoluteError16Bit, $inner.maxAbsoluteError16Bit,
            (($means.Keys | Where-Object { $_ -ne '0,0' } | ForEach-Object { '{0:N0}' -f $means[$_] }) -join ' '))
        Write-Host ("  ms: " + (($times.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
    }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$results | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
if (@($results | ForEach-Object { $_.Values | Where-Object { $_ -is [bool] -and -not $_ } }).Count) {
    throw 'At least one zoomed-view proof failed'
}
