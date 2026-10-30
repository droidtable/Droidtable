param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024
)

# White balance (temperature) and color calibration (channelmixerrgb) edits on the Windows host. Per fixture RAW
# with its own sidecar (both modules active, CAT on):
#   cc-5000k: color calibration illuminant D at 5000 K (x/y from the daylight locus);
#   cc-none-wb: color calibration adaptation "none" plus a white balance coefficient edit (preset user defined) in one
#     save, the darkroom's way to move white balance into the white balance module;
#   wb-only: a white balance coefficient edit while the CAT stays active.
# Each sidecar equals the fixture's plus exactly those edits (independent oracle), the render differs from the
# baseline, and desktop darktable reloads the sidecar and renders pixel-identical to the engine.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-wb-cc\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
        $xmpLocal = Join-Path $local $case.xmpPath
        $entry = [ordered]@{ id = $id }

        $prefix = Join-Path $dir 'params'
        $info = (& $python -B (Join-Path $PSScriptRoot 'prepare_wb_cc_params.py') $xmpLocal $prefix) | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0) { throw "prepare_wb_cc_params.py failed for $id" }
        $entry.ccAdaptation = $info.ccAdaptation; $entry.ccIlluminant = $info.ccIlluminant; $entry.wbPreset = $info.wbPreset
        $ccP = "$($info.channelmixerrgbPriority)"; $wbP = "$($info.temperaturePriority)"
        $cc5000 = "$prefix-cc-5000k.bin"; $ccNone = "$prefix-cc-none.bin"; $wbUser = "$prefix-wb-user.bin"
        $spec = Join-Path $dir 'spec.json'
        function Write-Specs([object[]]$Edits) {
            $list = @($Edits | ForEach-Object { @{ operation = $_[0]; params = $_[1]; priority = [int]$_[2]; enabled = $true } })
            ConvertTo-Json -InputObject $list -Depth 4 | Set-Content -LiteralPath $spec -Encoding UTF8
        }

        $r0 = Invoke-Step $dir 'baseline' $raw $xmpLocal @()
        $base = Join-Path $r0 'render.png'
        foreach ($c in @(
                @{ n = 'cc5000k'; e = @(, @('channelmixerrgb', $cc5000, $ccP)) },
                @{ n = 'ccNoneWb'; e = @(@('channelmixerrgb', $ccNone, $ccP), @('temperature', $wbUser, $wbP)) },
                @{ n = 'wbOnly'; e = @(, @('temperature', $wbUser, $wbP)) })) {
            $args = @(); foreach ($e in $c.e) { $args += @($e[0], $e[1], $e[2]) }
            $w = Invoke-Step $dir $c.n $raw $xmpLocal $args
            Write-Specs $c.e
            $entry["$($c.n)IsTheEdit"] = Test-Oracle $xmpLocal (Join-Path $w 'sidecar.xmp') $spec
            $entry["$($c.n)ChangesPixels"] = ((& $pixels -First $base -Second (Join-Path $w 'render.png')).changedSamples -gt 0)
            $entry["$($c.n)DesktopReload"] = Test-DesktopReload $dir "reload-$($c.n)" $raw (Join-Path $w 'sidecar.xmp') (Join-Path $w 'render.png')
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
if ($failed.Count) { throw 'At least one white balance / color calibration check failed' }