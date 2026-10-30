param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-8136'),
    [string[]]$Workflows = @('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)',
        'display-referred (legacy)', 'none'),
    [int]$Dimension = 1024
)

# darktable's workflow preference (plugins/darkroom/workflow, "auto-apply pixel workflow defaults") for a RAW without
# sidecar. Per fixture RAW, copied ALONE into a folder, and per workflow:
#   1. desktop darktable-cli --conf plugins/darkroom/workflow=X with no sidecar -> darktable's default sidecar and render
#   2. engine: open and close the RAW with the startup workflow, then dd_host_set_workflow(X) at runtime, open(raw, NULL),
#      write the sidecar, render: the sidecar equals the desktop's except import_timestamp, the render is pixel-identical
# and the workflows give different default histories (the setting has an effect).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-workflow\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
if (-not (Test-Path -LiteralPath $probe)) { throw 'Build the host adapter first (tools\Build-HostAdapter.ps1)' }
$oldPath = $env:PATH; $oldThreads = $env:OMP_NUM_THREADS; $oldWorkflow = $env:DD_PROBE_WORKFLOW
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
    $text = [IO.File]::ReadAllText($Path)
    $text = [regex]::Replace($text, 'darktable:import_timestamp="[^"]*"', 'darktable:import_timestamp="0"')
    [IO.File]::WriteAllText($Destination, $text, (New-Object Text.UTF8Encoding $false))
}
function Invoke-DesktopRender([string]$Directory, [string]$RawName, [string]$Workflow) {
    $args = @($RawName, 'render.png', '--width', "$Dimension", '--height', "$Dimension", '--hq', 'true', '--upscale', 'false',
        '--apply-custom-presets', 'false', '--icc-type', 'SRGB', '--icc-intent', 'RELATIVE_COLORIMETRIC', '--core',
        '--disable-opencl', '--library', ':memory:', '--configdir', 'cfg', '--cachedir', 'cache', '--tmpdir', 'tmp',
        '--conf', 'opencl=false', '--conf', 'write_sidecar_files=on import', '--conf', 'plugins/imageio/format/png/bpp=16',
        '--conf', "plugins/darkroom/workflow=$Workflow")
    $code = Invoke-Native $cli $args $Directory (Join-Path $Directory 'cli.log')
    if ($code -ne 0 -or -not (Test-Path (Join-Path $Directory 'render.png'))) { throw "darktable-cli failed in $Directory" }
}

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $case = @($inventory.cases | Where-Object id -eq $id)[0]
        $rawLocal = Join-Path $local $case.rawPath
        if ((Get-Sha256 $rawLocal) -ne $case.rawSha256) { throw "Fixture $id does not match fixtures.json" }
        $name = Split-Path -Leaf $case.rawPath
        $env:OMP_NUM_THREADS = if (@('canon-cr2-masks-7894', 'canon-cr2-masks-8136') -contains $id) { '1' } else { $null }
        if ($null -eq $env:OMP_NUM_THREADS) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }
        $histories = @{}
        foreach ($workflow in $Workflows) {
            $slug = ($workflow -replace '[^A-Za-z]+', '-').Trim('-')
            $dir = Join-Path $run "$id\$slug"; [void](New-Item -ItemType Directory -Path $dir)
            $desktop = Join-Path $dir 'desktop'; [void](New-Item -ItemType Directory -Path $desktop)
            Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $desktop $name)
            Invoke-DesktopRender $desktop $name $workflow
            $desktopXmp = Join-Path $desktop "$name.xmp"
            if (-not (Test-Path -LiteralPath $desktopXmp)) { throw 'darktable did not create a default sidecar' }

            $inputs = Join-Path $dir 'inputs'; [void](New-Item -ItemType Directory -Path $inputs)
            Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $inputs $name)
            $engine = Join-Path $dir 'engine'; [void](New-Item -ItemType Directory -Path $engine)
            $env:DD_PROBE_WORKFLOW = $workflow
            $probeArgs = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'),
                $engine, (Join-Path $inputs $name), "$Dimension")
            $code = Invoke-Native $probe $probeArgs $engine (Join-Path $engine 'probe.log')
            Remove-Item env:DD_PROBE_WORKFLOW
            if ($code -ne 0) { throw "Engine probe failed ($engine): $(Get-Content (Join-Path $engine 'probe.log') -Raw)" }

            Set-ImportTimestamp $desktopXmp (Join-Path $dir 'desktop-normalized.xmp')
            Set-ImportTimestamp (Join-Path $engine 'sidecar.xmp') (Join-Path $dir 'engine-normalized.xmp')
            & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') (Join-Path $dir 'desktop-normalized.xmp') (Join-Path $dir 'engine-normalized.xmp') > (Join-Path $dir 'compare.log')
            $sidecarEqual = ($LASTEXITCODE -eq 0)
            $pixels = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $desktop 'render.png') -Second (Join-Path $engine 'render.png')
            $history = ([regex]::Matches([IO.File]::ReadAllText((Join-Path $dir 'engine-normalized.xmp')),
                'darktable:operation="([^"]+)"') | ForEach-Object { $_.Groups[1].Value }) -join ','
            $histories[$workflow] = $history
            $entry = [ordered]@{
                id = $id; workflow = $workflow; history = $history
                sidecarEqualsDesktop = $sidecarEqual
                renderIdenticalToDesktop = ($pixels.changedSamples -eq 0)
                metrics = $pixels
            }
            $results += $entry
            Write-Host ("{0} [{1}]: sidecar={2} render={3} history={4}" -f $id, $workflow,
                $(if ($sidecarEqual) { 'PASS' } else { 'FAIL' }), $(if ($entry.renderIdenticalToDesktop) { 'PASS' } else { 'FAIL' }), $history)
        }
        $distinct = @($histories.Values | Sort-Object -Unique).Count
        $results += [ordered]@{ id = $id; workflowsChangeTheDefaultHistory = ($distinct -gt 1) }
    }
} finally {
    $env:PATH = $oldPath
    if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }
    if ($null -eq $oldWorkflow) { Remove-Item env:DD_PROBE_WORKFLOW -ErrorAction SilentlyContinue } else { $env:DD_PROBE_WORKFLOW = $oldWorkflow }
}
$results | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
$failed = @($results | ForEach-Object { $_.GetEnumerator() | Where-Object { $_.Value -is [bool] -and -not $_.Value } })
if ($failed.Count) { throw 'At least one workflow check failed' }
