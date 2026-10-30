param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024
)

# Incremental preview (dd_host_render_preview) on the Windows host. Per fixture RAW with its own sidecar, one engine
# session renders a preview, then applies a sequence of edits and renders a preview after each:
#   exposure +0.5 EV, a white balance coefficient edit, local contrast detail +0.2 (when active), exposure off,
#   exposure on again; then once more without a change.
# The persistent pipe reuses cached module output, so every preview must still equal a fresh render: desktop
# darktable reloads the sidecar written at that point and renders it with --hq false, pixel-identical required.
# Each edit must change the pixels, the unchanged repeat must equal the last preview and be faster than the first.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-preview\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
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
function Invoke-DesktopRender([string]$Directory, [string]$RawName, [string]$XmpName, [string]$Hq = 'true') {
    # relative output name: darktable-cli strips backslashes of path outputs
    $args = @($RawName)
    if ($XmpName) { $args += $XmpName }
    $args += @('render.png', '--width', "$Dimension", '--height', "$Dimension", '--hq', $Hq, '--upscale', 'false',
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

$pixels = Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1'
function Test-DesktopReload([string]$Dir, [string]$Name, [string]$Raw, [string]$Xmp, [string]$EngineRender) {
    $r = Join-Path $Dir $Name; [void](New-Item -ItemType Directory -Path $r)
    Copy-Item -LiteralPath $Raw -Destination (Join-Path $r (Split-Path -Leaf $Raw))
    Copy-Item -LiteralPath $Xmp -Destination (Join-Path $r 'reload.xmp')
    Invoke-DesktopRender $r (Split-Path -Leaf $Raw) 'reload.xmp' 'false'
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
        $wb = (& $python -B (Join-Path $PSScriptRoot 'prepare_wb_cc_params.py') $xmpLocal $prefix) | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0) { throw "prepare_wb_cc_params.py failed for $id" }
        $expFile = Join-Path $dir 'exposure.bin'
        $exp = (& $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $xmpLocal exposure $expFile) | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0) { throw "prepare_host_edit_params.py exposure failed for $id" }
        $expP = "$($exp.instancePriority)"
        $edits = @('exposure', $expFile, $expP, 'temperature', "$prefix-wb-user.bin", "$($wb.temperaturePriority)")
        $steps = @('exposure', 'whiteBalance')
        $lcFile = Join-Path $dir 'bilat.bin'
        $lc = $null
        try { $lc = (& $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $xmpLocal bilat $lcFile 2>$null) | ConvertFrom-Json } catch { }
        if ($lc -and $LASTEXITCODE -eq 0) { $edits += @('bilat', $lcFile, "$($lc.instancePriority)"); $steps += 'localContrast' }
        $edits += @('exposure', "$expFile.original", "${expP}:off", 'exposure', $expFile, "${expP}:on")
        $steps += @('exposureOff', 'exposureOn')

        $work = Join-Path $dir 'engine'; [void](New-Item -ItemType Directory -Path $work)
        $env:DD_PROBE_SIDECAR = $xmpLocal; $env:DD_PROBE_PREVIEW = '1'
        try { Invoke-Probe $work $raw $edits } finally { Remove-Item env:DD_PROBE_SIDECAR, env:DD_PROBE_PREVIEW -ErrorAction SilentlyContinue }
        $times = @{}
        foreach ($m in (Select-String -LiteralPath (Join-Path $work 'probe.log') -Pattern '^preview (\S+) ms=([\d.]+)').Matches) {
            $times[$m.Groups[1].Value] = [double]$m.Groups[2].Value
        }
        $entry.previewMs = $times
        $previous = Join-Path $work 'preview-0.png'
        $entry.previewDesktopReload = Test-DesktopReload $dir 'reload-0' $raw (Join-Path $work 'sidecar-0.xmp') $previous
        for ($n = 1; $n -le $steps.Count; $n++) {
            $step = $steps[$n - 1]; $current = Join-Path $work "preview-$n.png"
            $entry["${step}ChangesPixels"] = ((& $pixels -First $previous -Second $current).changedSamples -gt 0)
            $entry["${step}DesktopReload"] = Test-DesktopReload $dir "reload-$n" $raw (Join-Path $work "sidecar-$n.xmp") $current
            $previous = $current
        }
        $entry.repeatIsUnchanged = ((& $pixels -First $previous -Second (Join-Path $work 'preview-repeat.png')).changedSamples -eq 0)
        $entry.repeatIsFaster = $times['repeat'] -lt $times['0']
        $entry.fixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256)
        $results += $entry
        $flags = $entry.GetEnumerator() | Where-Object { $_.Value -is [bool] }
        Write-Host ("{0}: {1}" -f $id, (($flags | ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' '))
        Write-Host ("  preview ms: {0}" -f (($times.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join ' '))
    }
} finally {
    $env:PATH = $oldPath
    if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }
}
$results | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
$failed = @($results | ForEach-Object { $_.GetEnumerator() | Where-Object { $_.Value -is [bool] -and -not $_.Value } })
if ($failed.Count) { throw 'At least one incremental preview check failed' }