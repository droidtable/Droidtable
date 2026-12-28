param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# The always-on modules of every RAW import, edited like the app's cards (protocol 23): raw black/white point
# (rawprepare v2), demosaic (v6), input color profile (colorin v7) and output color profile (colorout v5), step by step
# in one native session per fixture, starting from each fixture's own (camera-dependent) params. The engine's image
# options (dd_host_image_options) must report a Bayer RAW with the standard color matrix. Each candidate must equal the
# opened sidecar plus exactly the requested edits (XMP oracle, no blending); every preview except the export-only
# colorout step must change pixels and be pixel-identical to desktop darktable reloading the candidate. colorout is
# proven on desktop exports: the candidate exported with its own profile must differ from the same export forced to
# sRGB. An unchanged repeat and the final HQ render are checked as well.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-default-modules\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_IMAGE_OPTIONS') {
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

function Compare-Pixels([string]$First, [string]$Second) {
    (& (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $First -Second $Second).changedSamples -eq 0
}

function Invoke-Cli([string]$Dir, [string]$Raw, [string]$Xmp, [string]$Hq, [string[]]$Icc) {
    [void](New-Item -ItemType Directory -Path $Dir)
    Copy-Item -LiteralPath $Raw -Destination (Join-Path $Dir (Split-Path -Leaf $Raw))
    Copy-Item -LiteralPath $Xmp -Destination (Join-Path $Dir 'reload.xmp')
    $args = @((Split-Path -Leaf $Raw), 'reload.xmp', 'render.png', '--width', "$Dimension", '--height', "$Dimension",
        '--hq', $Hq, '--upscale', 'false', '--apply-custom-presets', 'false') + $Icc + @('--core', '--disable-opencl',
        '--library', ':memory:', '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp', '--conf', 'opencl=false',
        '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/imageio/format/png/bpp=16')
    Invoke-Native $cli $args $Dir (Join-Path $Dir 'cli.log')
    Join-Path $Dir 'render.png'
}

function Test-Reload([string]$Dir, [string]$Raw, [string]$Xmp, [string]$Render, [string]$Hq) {
    $srgb = @('--icc-type', 'SRGB', '--icc-intent', 'RELATIVE_COLORIMETRIC')
    Compare-Pixels $Render (Invoke-Cli $Dir $Raw $Xmp $Hq $srgb)
}

# the params of the last history item of [Operation] below history_end, decoded (darktable's gzNN base64 zlib form)
function Get-Params([string]$Xmp, [string]$Operation) {
    $doc = New-Object System.Xml.XmlDocument
    $doc.Load($Xmp)
    $description = $doc.SelectSingleNode('//*[local-name()="Description" and @*[local-name()="xmp_version"]]')
    $end = [int]$description.GetAttribute('history_end', 'http://darktable.sf.net/')
    $items = @($doc.SelectNodes('//*[local-name()="history"]/*[local-name()="Seq"]/*[local-name()="li"]'))
    $found = $null
    for ($i = 0; $i -lt [Math]::Min($end, $items.Count); $i++) {
        if ($items[$i].GetAttribute('operation', 'http://darktable.sf.net/') -eq $Operation) { $found = $items[$i] }
    }
    if (-not $found) { throw "No $Operation in $Xmp" }
    $text = $found.GetAttribute('params', 'http://darktable.sf.net/')
    if ($text.StartsWith('gz')) {
        $stream = New-Object IO.MemoryStream(, [Convert]::FromBase64String($text.Substring(4)))
        $stream.Position = 2
        $inflate = New-Object IO.Compression.DeflateStream($stream, [IO.Compression.CompressionMode]::Decompress)
        $out = New-Object IO.MemoryStream
        $inflate.CopyTo($out)
        return , $out.ToArray()
    }
    $bytes = New-Object byte[] ($text.Length / 2)
    for ($i = 0; $i -lt $bytes.Length; $i++) { $bytes[$i] = [Convert]::ToByte($text.Substring(2 * $i, 2), 16) }
    , $bytes
}

function Set-Int([byte[]]$Params, [int]$Offset, [int]$Value) { [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Offset, 4) }
function Set-Float([byte[]]$Params, [int]$Offset, [single]$Value) { [Array]::Copy([BitConverter]::GetBytes($Value), 0, $Params, $Offset, 4) }
function Set-UInt16([byte[]]$Params, [int]$Offset, [int]$Value) { [Array]::Copy([BitConverter]::GetBytes([uint16]$Value), 0, $Params, $Offset, 2) }
function Get-UInt16([byte[]]$Params, [int]$Offset) { [BitConverter]::ToUInt16($Params, $Offset) }
# picking a profile in the GUI sets its type and copies the profile's (empty) file name over the whole field
function Clear-Name([byte[]]$Params, [int]$Offset) { [Array]::Clear($Params, $Offset, 512) }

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
        $rp = Get-Params $xmp 'rawprepare'
        $dm = Get-Params $xmp 'demosaic'
        $ci = Get-Params $xmp 'colorin'
        $co = Get-Params $xmp 'colorout'
        if ($rp.Length -ne 32 -or $dm.Length -ne 48 -or $ci.Length -ne 1044 -or $co.Length -ne 520) { throw "Unexpected params sizes in $xmp" }
        $steps = @(
            @{ name = 'blackWhite'; op = 'rawprepare'; mv = 2; params = $rp; change = {
                for ($k = 0; $k -lt 4; $k++) { Set-UInt16 $rp (16 + 2 * $k) ((Get-UInt16 $rp (16 + 2 * $k)) + 64) }
                Set-UInt16 $rp 24 ((Get-UInt16 $rp 24) - 1500) } },
            @{ name = 'method'; op = 'demosaic'; mv = 6; params = $dm; change = { Set-Int $dm 12 0; Set-Float $dm 4 0.3 } },
            @{ name = 'captureSharpen'; op = 'demosaic'; mv = 6; params = $dm; change = { Set-Int $dm 44 1; Set-Float $dm 24 0.0 } },
            @{ name = 'working'; op = 'colorin'; mv = 7; params = $ci; change = { Set-Int $ci 528 21; Clear-Name $ci 532; Set-Int $ci 520 1 } },
            @{ name = 'input'; op = 'colorin'; mv = 7; params = $ci; change = { Set-Int $ci 0 1; Clear-Name $ci 4 } },
            @{ name = 'export'; op = 'colorout'; mv = 5; params = $co; change = { Set-Int $co 0 2; Clear-Name $co 4 } }
        )
        $files = @()
        foreach ($step in $steps) {
            & $step.change
            $file = Join-Path $dir "$($step.name).bin"
            [IO.File]::WriteAllBytes($file, $step.params)
            $files += $file
        }
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_IMAGE_OPTIONS = '1'
        $env:DD_PROBE_WORKFLOW = $Workflow
        $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $raw, "$Dimension")
        for ($n = 0; $n -lt $steps.Count; $n++) { $args += @($steps[$n].op, $files[$n], '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable_ext=(\d+)')) { throw 'The probe did not report the capability bits' }
        $bits = [uint32]$Matches[1]
        $options = @{}
        foreach ($line in Get-Content (Join-Path $work 'image-options.txt')) {
            if ($line -match '^([a-z]+)=(.*)$') { $options[$Matches[1]] = $Matches[2] }
        }
        $entry = [ordered]@{ id = $id; workflow = $Workflow; editableExtBits = $bits; options = $options
            capable = ($bits -band 0x78) -eq 0x78
            optionsBayerRaw = $options.raw -eq '1' -and $options.demosaic -eq '1' -and $options.sensor -eq 'bayer' -and
                $options.monochrome -eq '0' -and $options.sraw -eq '0' -and $options.gainmaps -eq '0'
            optionsStandardMatrix = @($options.input -split ',') -contains '11' }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $steps.Count; $n++) {
            $step = $steps[$n - 1]
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir 'spec.json'
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = $steps[$i].op; priority = 0; params = $files[$i]; enabled = $true; modversion = $steps[$i].mv }
            })
            ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
            & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
            $entry["$($step.name)Sidecar"] = $LASTEXITCODE -eq 0
            $current = Join-Path $work "preview-$n.png"
            if ($step.op -ne 'colorout') { $entry["$($step.name)ChangesPixels"] = -not (Compare-Pixels $previous $current) }
            $entry["$($step.name)DesktopPreview"] = Test-Reload (Join-Path $dir "reload-$n") $raw $candidate $current 'false'
            $previous = $current
        }
        # the export profile: desktop's export with the candidate's own profile differs from the forced sRGB one
        $own = Invoke-Cli (Join-Path $dir 'export-own') $raw (Join-Path $work "sidecar-$($steps.Count).xmp") 'false' @()
        $forced = Invoke-Cli (Join-Path $dir 'export-srgb') $raw (Join-Path $work "sidecar-$($steps.Count).xmp") 'false' @('--icc-type', 'SRGB')
        $entry.exportProfileApplies = -not (Compare-Pixels $own $forced)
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
    throw 'At least one default-module proof failed'
}
