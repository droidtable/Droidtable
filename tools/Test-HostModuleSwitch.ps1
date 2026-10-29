param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894'),
    [int]$Dimension = 1024
)

# Step 5: switching a module on or off is an edit (dd_host_set_module_state). Proof on the Windows host, per fixture RAW
# copied alone into a folder:
#   chain (RAW without sidecar): default -> sharpen switched on (S1) -> switched off (S2) -> on again (S3);
#   each sidecar equals the previous one plus exactly that edit (independent oracle); the "off" render is
#   pixel-identical to the default render and the "on again" render to S1's; desktop darktable reloads S2 and S3 and
#   renders pixel-identical to the engine.
#   real sidecar (fixtures whose XMP has local contrast switched off in the history): switch it on and check the
#   same things against the fixture's own sidecar.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-module-switch\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function Set-ImportTimestamp([string]$Path, [string]$Destination) {
    # the one value that legitimately differs between two imports of the same RAW
    $text = [IO.File]::ReadAllText($Path)
    $text = [regex]::Replace($text, 'darktable:import_timestamp="[^"]*"', 'darktable:import_timestamp="0"')
    [IO.File]::WriteAllText($Destination, $text, (New-Object Text.UTF8Encoding $false))
}
function Invoke-DesktopRender([string]$Directory, [string]$RawName, [string]$XmpName) {
    # relative output name: darktable-cli strips backslashes of path outputs
    $args = @($RawName)
    if ($XmpName) { $args += $XmpName }
    $args += @('render.png', '--width', "$Dimension", '--height', "$Dimension", '--hq', 'true', '--upscale', 'false',
        '--apply-custom-presets', 'false', '--icc-type', 'SRGB', '--icc-intent', 'RELATIVE_COLORIMETRIC', '--core',
        '--disable-opencl', '--library', ':memory:', '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp',
        '--conf', 'opencl=false', '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/imageio/format/png/bpp=16')
    foreach ($d in 'cfg', 'cache', 'tmp') { if (Test-Path (Join-Path $Directory $d)) { Remove-Item (Join-Path $Directory $d) -Recurse -Force } }
    $code = Invoke-Native $cli $args $Directory (Join-Path $Directory 'cli.log')
    if ($code -ne 0 -or -not (Test-Path (Join-Path $Directory 'render.png'))) { throw "darktable-cli failed in $Directory" }
}
function Invoke-Probe([string]$Work, [string]$Raw, [string[]]$Edit) {
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $Work, $Raw, "$Dimension") + $Edit
    $code = Invoke-Native $probe $args $Work (Join-Path $Work 'probe.log')
    if ($code -ne 0) { throw "Engine probe failed ($Work): $(Get-Content (Join-Path $Work 'probe.log') -Raw)" }
}

$compare = Join-Path $PSScriptRoot 'compare_xmp_semantics.py'
$pixels = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
function Invoke-Step([string]$Dir, [string]$Name, [string]$Raw, [string]$Sidecar, [string[]]$Edit) {
    $work = Join-Path $Dir $Name; [void](New-Item -ItemType Directory -Path $work)
    if ($Sidecar) { $env:DD_PROBE_SIDECAR = $Sidecar } else { Remove-Item env:DD_PROBE_SIDECAR -ErrorAction SilentlyContinue }
    try { Invoke-Probe $work $Raw $Edit } finally { Remove-Item env:DD_PROBE_SIDECAR -ErrorAction SilentlyContinue }
    $work
}
function Test-Oracle([string]$Before, [string]$After, [string]$Spec) {
    & $python -B $compare $Before $After --edits-json $Spec | Out-Null
    $LASTEXITCODE -eq 0
}
function Write-Spec([string]$Path, [string]$Operation, [string]$ParamsFile, [bool]$Enabled) {
    $spec = @(@{ operation = $Operation; params = $ParamsFile; priority = 0; enabled = $Enabled })
    ConvertTo-Json -InputObject $spec -Depth 4 | Set-Content -LiteralPath $Path -Encoding UTF8
}
function Test-DesktopReload([string]$Dir, [string]$Name, [string]$Raw, [string]$Xmp, [string]$EngineRender) {
    $r = Join-Path $Dir $Name; [void](New-Item -ItemType Directory -Path $r)
    Copy-Item -LiteralPath $Raw -Destination (Join-Path $r (Split-Path -Leaf $Raw))
    Copy-Item -LiteralPath $Xmp -Destination (Join-Path $r 'reload.xmp')
    Invoke-DesktopRender $r (Split-Path -Leaf $Raw) 'reload.xmp'
    (& $pixels -First $EngineRender -Second (Join-Path $r 'render.png')).changedSamples -eq 0
}

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $case = @($inventory.cases | Where-Object id -eq $id)[0]
        $rawLocal = Join-Path $local $case.rawPath
        if ((Get-Sha256 $rawLocal) -ne $case.rawSha256) { throw "Fixture $id does not match fixtures.json" }
        $name = Split-Path -Leaf $case.rawPath
        $dir = Join-Path $run $id; [void](New-Item -ItemType Directory -Path $dir)
        if ($id -like '*masks*') { $env:OMP_NUM_THREADS = '1' } else { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
        $inputs = Join-Path $dir 'inputs'; [void](New-Item -ItemType Directory -Path $inputs)
        $raw = Join-Path $inputs $name
        Copy-Item -LiteralPath $rawLocal -Destination $raw
        $entry = [ordered]@{ id = $id }

        # chain on the default history of a RAW without sidecar
        $sharpFile = Join-Path $dir 'sharpen.bin'
        & $python -B -c "import struct,sys; open(sys.argv[1],'wb').write(struct.pack('<fff',2.0,0.8,0.5))" $sharpFile
        $s0 = Invoke-Step $dir 'default' $raw $null @()
        $s1 = Invoke-Step $dir 'on' $raw $null @('sharpen', $sharpFile, '0')
        $s2 = Invoke-Step $dir 'off' $raw (Join-Path $s1 'sidecar.xmp') @('sharpen', $sharpFile, '0:off')
        $s3 = Invoke-Step $dir 'on-again' $raw (Join-Path $s2 'sidecar.xmp') @('sharpen', $sharpFile, '0:on')
        $spec = Join-Path $dir 'spec.json'
        Write-Spec $spec 'sharpen' $sharpFile $false
        $entry.switchOffIsOneEdit = Test-Oracle (Join-Path $s1 'sidecar.xmp') (Join-Path $s2 'sidecar.xmp') $spec
        Write-Spec $spec 'sharpen' $sharpFile $true
        $entry.switchOnAgainIsOneEdit = Test-Oracle (Join-Path $s2 'sidecar.xmp') (Join-Path $s3 'sidecar.xmp') $spec
        $entry.offRenderEqualsDefault = ((& $pixels -First (Join-Path $s0 'render.png') -Second (Join-Path $s2 'render.png')).changedSamples -eq 0)
        $entry.onRenderDiffersFromOff = ((& $pixels -First (Join-Path $s1 'render.png') -Second (Join-Path $s2 'render.png')).changedSamples -gt 0)
        $entry.onAgainRenderEqualsOn = ((& $pixels -First (Join-Path $s1 'render.png') -Second (Join-Path $s3 'render.png')).changedSamples -eq 0)
        $entry.desktopReloadOff = Test-DesktopReload $dir 'reload-off' $raw (Join-Path $s2 'sidecar.xmp') (Join-Path $s2 'render.png')
        $entry.desktopReloadOnAgain = Test-DesktopReload $dir 'reload-on-again' $raw (Join-Path $s3 'sidecar.xmp') (Join-Path $s3 'render.png')

        # an enabled module of the default history switched off
        $expFile = Join-Path $dir 'exposure.bin'
        & $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') (Join-Path $s0 'sidecar.xmp') exposure $expFile --priority 0 | Out-Null
        $original = "$expFile.original"
        $s4 = Invoke-Step $dir 'exposure-off' $raw (Join-Path $s1 'sidecar.xmp') @('exposure', $original, '0:off')
        Write-Spec $spec 'exposure' $original $false
        $entry.exposureOffIsOneEdit = Test-Oracle (Join-Path $s1 'sidecar.xmp') (Join-Path $s4 'sidecar.xmp') $spec
        $entry.exposureOffChangesPixels = ((& $pixels -First (Join-Path $s1 'render.png') -Second (Join-Path $s4 'render.png')).changedSamples -gt 0)
        $entry.desktopReloadExposureOff = Test-DesktopReload $dir 'reload-exposure-off' $raw (Join-Path $s4 'sidecar.xmp') (Join-Path $s4 'render.png')

        # the fixture's own sidecar, if it has local contrast switched off
        $xmpLocal = Join-Path $local $case.xmpPath
        $xmpText = [IO.File]::ReadAllText($xmpLocal)
        if ($xmpText -match 'darktable:operation="bilat"\s+darktable:enabled="0"' -or $id -eq 'canon-cr2-masks-7894') {
            $lcFile = Join-Path $dir 'bilat.bin'
            & $python -B -c "import sys; open(sys.argv[1],'wb').write(bytes.fromhex('010000000000003f0000003f0000803e0000003f'))" $lcFile
            $r1 = Invoke-Step $dir 'real-on' $raw $xmpLocal @('bilat', $lcFile, '0:on')
            Write-Spec $spec 'bilat' $lcFile $true
            $entry.realSidecarSwitchOnIsOneEdit = Test-Oracle $xmpLocal (Join-Path $r1 'sidecar.xmp') $spec
            $r0 = Invoke-Step $dir 'real-baseline' $raw $xmpLocal @()
            $entry.realSwitchOnChangesPixels = ((& $pixels -First (Join-Path $r0 'render.png') -Second (Join-Path $r1 'render.png')).changedSamples -gt 0)
            $entry.desktopReloadRealOn = Test-DesktopReload $dir 'reload-real-on' $raw (Join-Path $r1 'sidecar.xmp') (Join-Path $r1 'render.png')
        }
        # a module the custom order list already holds, switched on by its first edit (sharpen in IMG_7894's order)
        if ($xmpText -match 'iop_order_version="0"' -and $xmpText -notmatch 'darktable:operation="sharpen"') {
            $r2 = Invoke-Step $dir 'real-new-on' $raw $xmpLocal @('sharpen', $sharpFile, '0')
            $newSpec = @(@{ operation = 'sharpen'; params = $sharpFile; priority = 0; new = $true; modversion = 1 })
            ConvertTo-Json -InputObject $newSpec -Depth 4 | Set-Content -LiteralPath $spec -Encoding UTF8
            $entry.customOrderNewModuleIsOneEdit = Test-Oracle $xmpLocal (Join-Path $r2 'sidecar.xmp') $spec
            $entry.customOrderNewModuleChangesPixels = ((& $pixels -First (Join-Path $r0 'render.png') -Second (Join-Path $r2 'render.png')).changedSamples -gt 0)
            $entry.desktopReloadCustomOrderNew = Test-DesktopReload $dir 'reload-real-new' $raw (Join-Path $r2 'sidecar.xmp') (Join-Path $r2 'render.png')
        }
        $entry.fixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256)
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
if ($failed.Count) { throw 'At least one module-switch check failed' }