param(
    [Parameter(Mandatory = $true)]
    [string]$DarktableCli,
    [string]$FixtureId = 'canon-cr2-sample1',
    [string]$InventoryPath,
    [switch]$RecordPixelDifferences,
    [ValidateRange(0, 32768)]
    [int]$MaxDimension = 2048
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$localRoot = [IO.Path]::GetFullPath((Join-Path $root 'compatibility\local'))
if ([string]::IsNullOrWhiteSpace($InventoryPath)) {
    $InventoryPath = Join-Path $root 'compatibility\fixtures.json'
}
$inventory = Get-Content -Raw -LiteralPath $InventoryPath | ConvertFrom-Json
$target = Get-Content -Raw (Join-Path $root 'compatibility\darktable-target.json') | ConvertFrom-Json
$fixtures = @($inventory.cases | Where-Object { $_.id -eq $FixtureId })
if ($fixtures.Count -ne 1 -or $fixtures[0].status -ne 'available') {
    throw "Expected one available fixture: $FixtureId"
}
$fixture = $fixtures[0]
if ($FixtureId -notmatch '^[a-z0-9-]+$') { throw 'Invalid fixture ID' }
$cli = (Resolve-Path -LiteralPath $DarktableCli).Path

function Get-AssetPath([string]$RelativePath) {
    if ([string]::IsNullOrWhiteSpace($RelativePath)) { throw 'Missing asset path' }
    $path = [IO.Path]::GetFullPath((Join-Path $localRoot $RelativePath))
    if (-not $path.StartsWith($localRoot + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Fixture path escapes the local asset directory'
    }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing asset: $path" }
    return $path
}

function Get-Sha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Invoke-Cli([string[]]$CliArguments, [string]$LogPrefix) {
    # ProcessStartInfo avoids PowerShell treating native stderr diagnostics as exceptions.
    $quoted = foreach ($argument in $CliArguments) {
        '"' + (($argument -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"'
    }
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $cli
    $info.Arguments = $quoted -join ' '
    $info.WorkingDirectory = Split-Path -Parent $LogPrefix
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $info
    $watch = [Diagnostics.Stopwatch]::StartNew()
    try {
        [void]$process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        $watch.Stop()
        $stdout.Result | Set-Content -LiteralPath ($LogPrefix + '.stdout.txt') -Encoding UTF8
        $stderr.Result | Set-Content -LiteralPath ($LogPrefix + '.stderr.txt') -Encoding UTF8
        $result = [ordered]@{
            arguments = $CliArguments
            exitCode = $process.ExitCode
            elapsedSeconds = $watch.Elapsed.TotalSeconds
        }
        $result | ConvertTo-Json -Depth 5 |
            Set-Content -LiteralPath ($LogPrefix + '.command.json') -Encoding UTF8
        if ($process.ExitCode -ne 0) {
            throw "darktable-cli exited with $($process.ExitCode); see $LogPrefix.stderr.txt"
        }
        return $stdout.Result
    } finally {
        $process.Dispose()
    }
}

function Get-PixelSummary([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $decoder = [Windows.Media.Imaging.PngBitmapDecoder]::new(
            $stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
            [Windows.Media.Imaging.BitmapCacheOption]::OnDemand)
        $frame = $decoder.Frames[0]
        $bpp = $frame.Format.BitsPerPixel
        if ($bpp -ne 48 -and $bpp -ne 64) { throw "Expected 16-bit RGB/RGBA PNG, got $bpp bits per pixel" }
        $stride = [int][Math]::Ceiling($frame.PixelWidth * $bpp / 8)
        $rowsPerBlock = 64
        $pixels = New-Object byte[] ($stride * $rowsPerBlock)
        for ($row = 0; $row -lt $frame.PixelHeight; $row += $rowsPerBlock) {
            $rows = [Math]::Min($rowsPerBlock, $frame.PixelHeight - $row)
            $rectangle = [Windows.Int32Rect]::new(0, $row, $frame.PixelWidth, $rows)
            $frame.CopyPixels($rectangle, $pixels, $stride, 0)
            [void]$sha.TransformBlock($pixels, 0, $stride * $rows, $pixels, 0)
        }
        [void]$sha.TransformFinalBlock([byte[]]@(), 0, 0)
        return [ordered]@{
            width = $frame.PixelWidth
            height = $frame.PixelHeight
            pixelFormat = $frame.Format.ToString()
            pixelSha256 = [BitConverter]::ToString($sha.Hash).Replace('-', '').ToLowerInvariant()
        }
    } finally {
        $sha.Dispose()
        $stream.Dispose()
    }
}

$raw = Get-AssetPath $fixture.rawPath
$xmp = Get-AssetPath $fixture.xmpPath
if ((Get-Sha256 $raw) -ne $fixture.rawSha256 -or (Get-Sha256 $xmp) -ne $fixture.xmpSha256) {
    throw 'Fixture hashes do not match the inventory'
}
if (@($fixture.companions).Count -ne 0) { throw 'Companion-file fixtures are not supported by this initial runner' }

Add-Type -AssemblyName PresentationCore
$run = Join-Path $localRoot ('runs\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-' + [Guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $run)
$versionText = Invoke-Cli @('--version') (Join-Path $run 'version')
if ($versionText -notmatch '(?m)^darktable (\d+\.\d+\.\d+)\s*$') {
    throw 'Cannot identify a stable desktop version from CLI output'
}
$version = $Matches[1]
if ([version]$version -lt [version]$target.minimumDesktopVersion) {
    throw "Desktop version $version is below the required minimum"
}
$installRoot = Split-Path -Parent (Split-Path -Parent $cli)
$resources = Join-Path $installRoot 'share\darktable'
if (-not (Test-Path -LiteralPath $resources -PathType Container)) {
    throw 'Expected installation resources at share\darktable'
}
$defaultConfig = Join-Path $resources 'darktablerc'
$core = Join-Path $installRoot 'bin\libdarktable.dll'
$moduleRoot = Join-Path $installRoot 'lib\darktable'
foreach ($required in @($defaultConfig, $core, $moduleRoot)) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Missing installation component: $required" }
}
$binaries = @(Get-ChildItem -LiteralPath $moduleRoot -Recurse -File -Filter '*.dll')
if ($binaries.Count -eq 0) { throw 'No native module binaries found' }
$binaries += Get-Item -LiteralPath $core
$binaries | Sort-Object FullName | ForEach-Object {
    [ordered]@{
        path = $_.FullName.Substring($installRoot.Length + 1)
        sha256 = Get-Sha256 $_.FullName
        fileVersion = $_.VersionInfo.FileVersion
        productVersion = $_.VersionInfo.ProductVersion
    }
} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $run 'native-binaries.json') -Encoding UTF8
$overrides = [ordered]@{
    'opencl' = 'false'
    'write_sidecar_files' = 'never'
    'plugins/imageio/format/png/bpp' = '16'
    'plugins/imageio/format/png/compression' = '5'
}
Get-ChildItem -LiteralPath $resources -Recurse -File | Sort-Object FullName |
    ForEach-Object {
        [ordered]@{ path = $_.FullName.Substring($installRoot.Length + 1); sha256 = Get-Sha256 $_.FullName }
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $run 'resources.json') -Encoding UTF8
Get-ChildItem -LiteralPath (Split-Path -Parent $cli) -File -Filter '*.dll' | Sort-Object Name |
    ForEach-Object { [ordered]@{ name = $_.Name; sha256 = Get-Sha256 $_.FullName } } |
    ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $run 'runtime-dlls.json') -Encoding UTF8

$renders = @()
try {
    foreach ($iteration in 1..2) {
        $work = Join-Path $run "render-$iteration"
        foreach ($directory in @('config', 'cache', 'tmp', 'input')) {
            [void](New-Item -ItemType Directory -Path (Join-Path $work $directory))
        }
        $rawCopy = Join-Path $work ('input\' + [IO.Path]::GetFileName($raw))
        $xmpCopy = Join-Path $work ('input\' + [IO.Path]::GetFileName($xmp))
        Copy-Item -LiteralPath $raw -Destination $rawCopy
        Copy-Item -LiteralPath $xmp -Destination $xmpCopy
        $effectiveConfig = @(foreach ($line in Get-Content -LiteralPath $defaultConfig) {
            if ($line -match '^\s*([^#=]+)=') {
                if ($overrides.Contains($Matches[1].Trim())) { continue }
            }
            $line
        })
        $effectiveConfig += foreach ($key in $overrides.Keys) { "$key=$($overrides[$key])" }
        $configPath = Join-Path $work 'config\darktablerc'
        $effectiveConfig | Set-Content -LiteralPath $configPath -Encoding UTF8
        Copy-Item -LiteralPath $configPath -Destination (Join-Path $work 'effective-darktablerc.txt')
        [ordered]@{
            configuration = 'effective-darktablerc.txt'
            configurationSha256 = Get-Sha256 $configPath
            library = ':memory:'
            openclInitialization = 'disabled'
            customPresets = $false
            format = 'PNG'
            bitsPerChannel = 16
            maxWidth = $MaxDimension
            maxHeight = $MaxDimension
            highQualityResampling = $true
            upscale = $false
            iccType = 'SRGB'
            iccIntent = 'RELATIVE_COLORIMETRIC'
        } | ConvertTo-Json -Depth 5 |
            Set-Content -LiteralPath (Join-Path $work 'effective-settings.json') -Encoding UTF8
        $output = Join-Path $work 'reference.png'
        $arguments = @(
            $rawCopy, $xmpCopy, 'reference.png',
            '--width', "$MaxDimension", '--height', "$MaxDimension",
            '--hq', 'true', '--upscale', 'false',
            '--apply-custom-presets', 'false',
            '--icc-type', 'SRGB', '--icc-intent', 'RELATIVE_COLORIMETRIC',
            '--core', '--disable-opencl', '--library', ':memory:',
            '--configdir', (Join-Path $work 'config'),
            '--cachedir', (Join-Path $work 'cache'),
            '--tmpdir', (Join-Path $work 'tmp'),
            '--conf', 'opencl=false'
        )
        [void](Invoke-Cli $arguments (Join-Path $work 'export'))
        if (-not (Test-Path -LiteralPath $output -PathType Leaf)) { throw 'Renderer did not produce the expected PNG' }
        $pixels = Get-PixelSummary $output
        if ($MaxDimension -gt 0 -and [Math]::Max($pixels.width, $pixels.height) -gt $MaxDimension) {
            throw 'Export exceeded the requested dimensions'
        }
        if ((Get-Sha256 $rawCopy) -ne $fixture.rawSha256 -or (Get-Sha256 $xmpCopy) -ne $fixture.xmpSha256) {
            throw 'Staged input hashes changed during rendering'
        }
        $renders += [ordered]@{ output = $output; fileSha256 = Get-Sha256 $output; pixels = $pixels }
    }
    $repeatable = ($renders[0].pixels | ConvertTo-Json -Compress) -eq ($renders[1].pixels | ConvertTo-Json -Compress)
    $pixelError = $null
    if (-not $repeatable) {
        $pixelError = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
            -First $renders[0].output -Second $renders[1].output
    }
    [ordered]@{
        fixtureId = $FixtureId
        desktopVersion = $version
        cliSha256 = Get-Sha256 $cli
        coreSha256 = Get-Sha256 $core
        nativeBinaryManifest = 'native-binaries.json'
        binaryProvenance = 'User-supplied desktop installation; binary hashes identify the build, not verified source reproducibility.'
        baselineSourceCommit = $target.commit
        os = [Environment]::OSVersion.VersionString
        process64Bit = [Environment]::Is64BitProcess
        processorArchitecture = $env:PROCESSOR_ARCHITECTURE
        logicalProcessors = [Environment]::ProcessorCount
        powershellVersion = $PSVersionTable.PSVersion.ToString()
        clrVersion = [Environment]::Version.ToString()
        maxDimension = $MaxDimension
        outputProfile = 'Built-in sRGB'
        renderingIntent = 'relative colorimetric'
        processing = 'CPU-only'
        rawSha256 = $fixture.rawSha256
        xmpSha256 = $fixture.xmpSha256
        repeatablePixels = $repeatable
        pixelError = $pixelError
        renders = $renders
    } | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $run 'result.json') -Encoding UTF8
    if (-not $repeatable) {
        if (-not $RecordPixelDifferences) { throw "Pixel repeatability failed; see $run" }
        Write-Warning "Pixel repeatability failed; difference metrics recorded: $run"
    } else {
        Write-Host "Reference renders agree: $run"
    }
    Write-Output $run
} finally {
    if ((Get-Sha256 $raw) -ne $fixture.rawSha256 -or (Get-Sha256 $xmp) -ne $fixture.xmpSha256) {
        throw 'Original fixture assets changed during reference rendering'
    }
}
