param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894'),
    [string[]]$CaseIds = @()
)

# Image export (dd_host_export) on the Windows host against darktable-cli, which exports through darktable's disk
# storage. Per fixture RAW with its own sidecar and per case (format, format settings, size, quality, upscale, output
# profile and intent), the engine's expanded file name equals the path darktable-cli writes for the same pattern, and
# the file is byte-identical (SHA-256) or, when only embedded metadata differs, pixel-identical after decoding.
# PDF gets a smoke check (darktable-cli sizes PDF pages with a different formula), scaling mode a ratio check, and the
# guards (pattern leaving the RAW folder, existing output, unknown format setting) must reject the request.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore, WindowsBase
$root = Split-Path -Parent $PSScriptRoot
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_export_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$resources = Join-Path $HostRoot 'install\share\darktable'
$modules = Join-Path $HostRoot 'install\lib\darktable'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-export\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run -Force)
if (-not (Test-Path -LiteralPath $probe)) { throw 'Build the host adapter first (tools\Build-HostAdapter.ps1)' }
$oldPath = $env:PATH; $oldThreads = $env:OMP_NUM_THREADS
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$oldPath"
function Get-Sha256([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }
function Invoke-Native([string]$File, [string[]]$Arguments, [string]$WorkingDirectory, [string]$Log) {
    $quoted = foreach ($a in $Arguments) { '"' + (($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File; $info.Arguments = $quoted -join ' '; $info.WorkingDirectory = $WorkingDirectory
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $p = New-Object System.Diagnostics.Process; $p.StartInfo = $info
    [void]$p.Start(); $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync(); $p.WaitForExit()
    ($out.Result + "`n" + $err.Result) | Set-Content -LiteralPath $Log -Encoding UTF8
    $p.ExitCode
}
function Read-Pixels([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try {
        $decoder = [Windows.Media.Imaging.BitmapDecoder]::Create($stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
            [Windows.Media.Imaging.BitmapCacheOption]::OnLoad)
        $frame = $decoder.Frames[0]
        $converted = New-Object Windows.Media.Imaging.FormatConvertedBitmap($frame, [Windows.Media.PixelFormats]::Rgba64, $null, 0)
        $stride = $converted.PixelWidth * 8
        $bytes = New-Object byte[] ($stride * $converted.PixelHeight)
        $converted.CopyPixels($bytes, $stride, 0)
        [pscustomobject]@{ width = $converted.PixelWidth; height = $converted.PixelHeight; bytes = $bytes }
    } finally { $stream.Dispose() }
}
function Test-SameContent([string]$First, [string]$Second, [string]$Format) {
    if ((Get-Sha256 $First) -eq (Get-Sha256 $Second)) { return 'identical' }
    if ($Format -notin @('jpeg', 'png', 'tiff')) { return 'different' }
    $a = Read-Pixels $First; $b = Read-Pixels $Second
    if ($a.width -ne $b.width -or $a.height -ne $b.height) { return 'different' }
    if ([Linq.Enumerable]::SequenceEqual([byte[]]$a.bytes, [byte[]]$b.bytes)) { return 'pixels' }
    'different'
}
$iccNames = @{ 1 = 'SRGB'; 2 = 'ADOBERGB'; 3 = 'LIN_REC709'; 4 = 'LIN_REC2020'; 20 = 'REC709'; 21 = 'PROPHOTO_RGB'; 26 = 'DISPLAY_P3' }
$intentNames = @{ 0 = 'PERCEPTUAL'; 1 = 'RELATIVE_COLORIMETRIC'; 2 = 'SATURATION'; 3 = 'ABSOLUTE_COLORIMETRIC' }
$extensions = @{ jpeg = 'jpg'; png = 'png'; tiff = 'tif'; pdf = 'pdf'; ppm = 'ppm'; pfm = 'pfm' }
function Invoke-Export([string]$Work, [string]$Raw, [string]$Sidecar, [hashtable]$Case, [string]$Pattern) {
    [void](New-Item -ItemType Directory -Path $Work -Force)
    $args = @($resources, $modules, $Work, $Raw, $Case.format, "$($Case.w)", "$($Case.h)", "$([int]$Case.hq)",
        "$([int]$Case.upscale)", "$($Case.icc)", "$($Case.intent)", $Pattern) + @($Case.settings)
    $env:DD_PROBE_SIDECAR = $Sidecar
    if ($Case.scale) { $env:DD_PROBE_SCALE = "$($Case.scale)" } else { Remove-Item env:DD_PROBE_SCALE -ErrorAction SilentlyContinue }
    try { $code = Invoke-Native $probe $args $Work (Join-Path $Work 'probe.log') }
    finally { Remove-Item env:DD_PROBE_SIDECAR, env:DD_PROBE_SCALE -ErrorAction SilentlyContinue }
    $log = Get-Content (Join-Path $Work 'probe.log') -Raw
    $name = if ($log -match '(?m)^name=(.+?)\r?$') { $Matches[1] } else { $null }
    [pscustomobject]@{ code = $code; name = $name; file = (Join-Path $Work 'export.out'); log = $log }
}
function Invoke-Cli([string]$Dir, [string]$RawName, [hashtable]$Case) {
    # relative output directory: darktable-cli strips backslashes of path outputs and expands
    # <dir>/$(FILE_NAME).<ext> through the disk storage
    [void](New-Item -ItemType Directory -Path (Join-Path $Dir 'cli_exported'))
    $args = @($RawName, 'reload.xmp', 'cli_exported', '--out-ext', $extensions[$Case.format], '--width', "$($Case.w)",
        '--height', "$($Case.h)", '--hq', "$($Case.hq)".ToLowerInvariant(), '--upscale', "$($Case.upscale)".ToLowerInvariant(),
        '--apply-custom-presets', 'false')
    if ($Case.icc -ne -1) { $args += @('--icc-type', $iccNames[$Case.icc]) }
    if ($Case.intent -ne 4) { $args += @('--icc-intent', $intentNames[$Case.intent]) }
    $args += @('--core', '--disable-opencl', '--library', ':memory:', '--configdir', 'cfg', '--cachedir', 'cache',
        '--tmpdir', 'tmp', '--conf', 'opencl=false', '--conf', 'write_sidecar_files=never')
    foreach ($s in $Case.settings) { $args += @('--conf', "plugins/imageio/format/$($Case.format)/$s") }
    $code = Invoke-Native $cli $args $Dir (Join-Path $Dir 'cli.log')
    $files = @(Get-ChildItem -LiteralPath (Join-Path $Dir 'cli_exported') -File)
    if ($code -ne 0 -or $files.Count -ne 1) { throw "darktable-cli failed in $Dir" }
    $files[0]
}

$cases = @(
    @{ id = 'jpeg-q90-srgb'; format = 'jpeg'; w = 1024; h = 1024; hq = $true; upscale = $false; icc = 1; intent = 1; settings = @('quality=90', 'subsample=0') },
    @{ id = 'jpeg-q60-image'; format = 'jpeg'; w = 900; h = 600; hq = $false; upscale = $false; icc = -1; intent = 4; settings = @('quality=60', 'subsample=2') },
    @{ id = 'jpeg-q60-srgb-sub2'; format = 'jpeg'; w = 900; h = 600; hq = $false; upscale = $false; icc = 1; intent = 1; settings = @('quality=60', 'subsample=2') },
    @{ id = 'jpeg-q60-image-sub0'; format = 'jpeg'; w = 900; h = 600; hq = $false; upscale = $false; icc = -1; intent = 4; settings = @('quality=60', 'subsample=0') },
    @{ id = 'png-16'; format = 'png'; w = 1024; h = 768; hq = $true; upscale = $false; icc = 2; intent = 0; settings = @('bpp=16', 'compression=5') },
    @{ id = 'png-8'; format = 'png'; w = 640; h = 640; hq = $false; upscale = $false; icc = 1; intent = 1; settings = @('bpp=8', 'compression=9') },
    @{ id = 'tiff-16-deflate'; format = 'tiff'; w = 800; h = 800; hq = $true; upscale = $false; icc = 2; intent = 0; settings = @('bpp=16', 'compress=1', 'compresslevel=6', 'shortfile=0') },
    @{ id = 'tiff-32-float'; format = 'tiff'; w = 512; h = 512; hq = $false; upscale = $false; icc = 4; intent = 1; settings = @('bpp=32', 'compress=0', 'pixelformat=0', 'shortfile=1') },
    @{ id = 'ppm'; format = 'ppm'; w = 640; h = 480; hq = $true; upscale = $false; icc = 1; intent = 1; settings = @() },
    @{ id = 'pfm'; format = 'pfm'; w = 512; h = 512; hq = $false; upscale = $false; icc = 3; intent = 1; settings = @() },
    @{ id = 'jpeg-upscale'; format = 'jpeg'; w = 7000; h = 7000; hq = $true; upscale = $true; icc = 1; intent = 1; settings = @('quality=95') }
)
$pattern = '$(FILE_FOLDER)/cli_exported/$(FILE_NAME)'
$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)[0]
        $rawLocal = Join-Path $local $fixture.rawPath
        if ((Get-Sha256 $rawLocal) -ne $fixture.rawSha256) { throw "Fixture $id does not match fixtures.json" }
        $xmpLocal = Join-Path $local $fixture.xmpPath
        $rawName = Split-Path -Leaf $fixture.rawPath
        if ($id -like '*masks*') { $env:OMP_NUM_THREADS = '1' } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
        $dir = Join-Path $run $id; [void](New-Item -ItemType Directory -Path $dir)
        $inputs = Join-Path $dir 'inputs'; [void](New-Item -ItemType Directory -Path $inputs)
        $raw = Join-Path $inputs $rawName
        Copy-Item -LiteralPath $rawLocal -Destination $raw
        $entry = [ordered]@{ id = $id }

        foreach ($case in @($cases | Where-Object { $CaseIds.Count -eq 0 -or $CaseIds -contains $_.id })) {
            $engine = Invoke-Export (Join-Path $dir "engine-$($case.id)") $raw $xmpLocal $case $pattern
            if ($engine.code -ne 0) { throw "Engine export $($case.id) failed: $($engine.log)" }
            $c = Join-Path $dir "cli-$($case.id)"; [void](New-Item -ItemType Directory -Path $c)
            Copy-Item -LiteralPath $raw -Destination (Join-Path $c $rawName)
            Copy-Item -LiteralPath $xmpLocal -Destination (Join-Path $c 'reload.xmp')
            $written = Invoke-Cli $c $rawName $case
            $entry["$($case.id)Name"] = ($engine.name -ceq "cli_exported/$($written.Name)")
            $same = Test-SameContent $engine.file $written.FullName $case.format
            $entry["$($case.id)Match"] = $same
            $entry["$($case.id)Content"] = ($same -ne 'different')
        }

        $pdf = @{ format = 'pdf'; w = 0; h = 0; hq = $true; upscale = $false; icc = 1; intent = 1; settings = @('size=a4', 'orientation=0', 'border=0 mm', 'dpi=150', 'bpp=8', 'compression=1', 'mode=0', 'icc=1') }
        $p = Invoke-Export (Join-Path $dir 'engine-pdf') $raw $xmpLocal $pdf '$(FILE_FOLDER)/darktable_exported/$(FILE_NAME)'
        $head = if ($p.code -eq 0) { [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($p.file), 0, 5) } else { '' }
        $entry.pdfSmoke = ($p.code -eq 0 -and $p.name -ceq "darktable_exported/$([IO.Path]::GetFileNameWithoutExtension($rawName)).pdf" -and $head -eq '%PDF-')

        $half = Invoke-Export (Join-Path $dir 'engine-scale-half') $raw $xmpLocal @{ format = 'png'; w = 0; h = 0; hq = $false; upscale = $false; icc = 1; intent = 1; settings = @('bpp=8'); scale = 0.5 } $pattern
        $quarter = Invoke-Export (Join-Path $dir 'engine-scale-quarter') $raw $xmpLocal @{ format = 'png'; w = 0; h = 0; hq = $false; upscale = $false; icc = 1; intent = 1; settings = @('bpp=8'); scale = 0.25 } $pattern
        if ($half.code -ne 0 -or $quarter.code -ne 0) { throw "Scaled export failed: $($half.log) $($quarter.log)" }
        $a = Read-Pixels $half.file; $b = Read-Pixels $quarter.file
        $entry.scaleRatio = ([math]::Abs($a.width - 2 * $b.width) -le 2 -and [math]::Abs($a.height - 2 * $b.height) -le 2)

        $jpeg = $cases[0]
        $badSetting = $jpeg.Clone(); $badSetting.settings = @('../../write_sidecar_files=on import')
        $entry.rejectsEscape = ((Invoke-Export (Join-Path $dir 'reject-escape') $raw $xmpLocal $jpeg '$(FILE_FOLDER)/../$(FILE_NAME)').code -ne 0)
        $entry.rejectsUnknownSetting = ((Invoke-Export (Join-Path $dir 'reject-setting') $raw $xmpLocal $badSetting $pattern).code -ne 0)
        $existing = Join-Path $dir 'reject-existing'; [void](New-Item -ItemType Directory -Path $existing)
        Set-Content -LiteralPath (Join-Path $existing 'export.out') -Value 'keep'
        $entry.rejectsExistingOutput = ((Invoke-Export $existing $raw $xmpLocal $jpeg $pattern).code -ne 0 -and
            (Get-Content -LiteralPath (Join-Path $existing 'export.out') -Raw).Trim() -eq 'keep')
        $entry.fixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $fixture.rawSha256)
        $results += $entry
        $flags = $entry.GetEnumerator() | Where-Object { $_.Value -is [bool] }
        Write-Host ("{0}: {1}" -f $id, (($flags | ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' '))
    }
} finally {
    $env:PATH = $oldPath
    if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }
}
$results | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
$failed = @($results | ForEach-Object { $_.GetEnumerator() | Where-Object { $_.Value -is [bool] -and -not $_.Value } })
if ($failed.Count) { throw 'At least one export check failed' }
