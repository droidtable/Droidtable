param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# The 30 borders v4 parameters (120 bytes: color[3], aspect, aspect_text[20], aspect_orient, size, pos_h,
# pos_h_text[20], pos_v, pos_v_text[20], frame_size, frame_offset, frame_color[3], max_border_size, basis — the
# app's "Framing" module), edited step by step in one native session per fixture. Each candidate must equal the
# opened sidecar plus exactly the requested borders edits (XMP oracle; the first edit switches the module on as
# "new"), every incremental preview must change pixels and be pixel-identical to desktop darktable reloading the
# candidate; an unchanged repeat and the final HQ render are checked as well. Index = byte offset / 4.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-framing\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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

function Compare-Overlap([string]$First, [string]$Second) {
    # borders changes the output canvas, so incremental previews can differ in size: compare the
    # overlapping top-left region of the two 16-bit RGB images (same metric as Compare-ReferencePixels).
    Add-Type -AssemblyName PresentationCore
    $streams = @()
    try {
        $frames = @(foreach ($path in @($First, $Second)) {
            $stream = [IO.File]::OpenRead((Resolve-Path -LiteralPath $path).Path)
            $streams += $stream
            $decoder = [Windows.Media.Imaging.PngBitmapDecoder]::new(
                $stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
                [Windows.Media.Imaging.BitmapCacheOption]::OnDemand)
            $decoder.Frames[0]
        })
        $w = [Math]::Min($frames[0].PixelWidth, $frames[1].PixelWidth)
        $h = [Math]::Min($frames[0].PixelHeight, $frames[1].PixelHeight)
        if ($w -lt 1 -or $h -lt 1) { return $false }
        $stride = $w * 6
        $a = New-Object byte[] $stride
        $b = New-Object byte[] $stride
        $changed = 0L
        for ($row = 0; $row -lt $h; $row++) {
            $frames[0].CopyPixels([Windows.Int32Rect]::new(0, $row, $w, 1), $a, $stride, 0)
            $frames[1].CopyPixels([Windows.Int32Rect]::new(0, $row, $w, 1), $b, $stride, 0)
            for ($i = 0; $i -lt $stride; $i += 2) {
                $x = $a[$i] -bor ($a[$i + 1] -shl 8); $y = $b[$i] -bor ($b[$i + 1] -shl 8)
                if ([Math]::Abs($x - $y) -ne 0) { $changed++ }
            }
        }
        return $changed -eq 0
    } finally { foreach ($s in $streams) { $s.Dispose() } }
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
        # borders v4 defaults, as ModuleLayouts.defaultParams("borders") writes them: white border, constant
        # border (aspect -1), auto orientation, size 10 %, centered, no frame line, frame offset centered,
        # black frame line, max_border_size on, auto basis
        $p = New-Object byte[] 120
        Set-Float $p 0 1.0; Set-Float $p 1 1.0; Set-Float $p 2 1.0   # border color white
        Set-Float $p 3 -1.0                                            # aspect: constant border
        Set-Float $p 10 0.1                                            # size 10 %
        Set-Float $p 11 0.5; Set-Float $p 17 0.5                       # position centered
        Set-Float $p 24 0.5                                            # frame line offset centered
        Set-Int $p 28 1                                                # max_border_size (legacy-only in v4)
        $steps = @(
            @{ name = 'size'; sets = @(@{ i = 10; int = $false; v = 0.25 }) },
            @{ name = 'aspect169'; sets = @(@{ i = 3; int = $false; v = (16.0 / 9.0) }) },
            @{ name = 'position'; sets = @(@{ i = 11; int = $false; v = 0.25 }, @{ i = 17; int = $false; v = 0.75 }) },
            @{ name = 'frameline'; sets = @(@{ i = 23; int = $false; v = 0.5 }, @{ i = 24; int = $false; v = 0.2 },
                @{ i = 25; int = $false; v = 1.0 }, @{ i = 26; int = $false; v = 0.0 }, @{ i = 27; int = $false; v = 0.0 },
                @{ i = 29; int = $true; v = 1 }) }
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
        foreach ($file in $files) { $args += @('borders', $file, '0') }
        Invoke-Native $probe $args $work (Join-Path $work 'probe.log')

        $probeLog = (Get-Content (Join-Path $work 'probe.log')) -join "`n"
        if (-not ($probeLog -match 'editable=(\d+)')) { throw 'The probe did not report the capability bits' }
        $entry = [ordered]@{ id = $id; workflow = $Workflow; editableBits = [int]$Matches[1]
            bordersCapable = ([int]$Matches[1] -band (1 -shl 26)) -ne 0 }
        $baseline = Join-Path $work 'sidecar-0.xmp'
        $baselineDoc = New-Object System.Xml.XmlDocument
        $baselineDoc.Load($baseline)
        $isNew = $baselineDoc.SelectNodes('//*[local-name()="li" and @*[local-name()="operation"]="borders"]').Count -eq 0
        $previous = Join-Path $work 'preview-0.png'
        for ($n = 1; $n -le $files.Count; $n++) {
            $name = $steps[$n - 1].name
            $candidate = Join-Path $work "sidecar-$n.xmp"
            $spec = Join-Path $dir 'spec.json'
            $edits = @(for ($i = 0; $i -lt $n; $i++) {
                @{ operation = 'borders'; priority = 0; params = $files[$i]; enabled = $true; new = ($i -eq 0 -and $isNew); modversion = 4 }
            })
            ConvertTo-Json -InputObject $edits | Set-Content -LiteralPath $spec -Encoding UTF8
            & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $baseline $candidate --edits-json $spec | Out-Null
            $entry["${name}Sidecar"] = $LASTEXITCODE -eq 0
            $current = Join-Path $work "preview-$n.png"
            $entry["${name}ChangesPixels"] = -not (Compare-Overlap $previous $current)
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
    throw 'At least one framing proof failed'
}
