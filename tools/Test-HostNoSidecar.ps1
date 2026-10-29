param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-7894', 'canon-cr2-masks-8136'),
    [int]$Dimension = 1024
)

# Step 5 precondition (owner decision 2026-10-26): a RAW without sidecar opens with darktable's default history and the
# first sidecar is created on the first save. Proof on the Windows host for each fixture RAW, copied ALONE into a
# folder (its fixture XMP is never used):
#   1. desktop darktable-cli with no sidecar -> the default sidecar and render darktable itself creates
#   2. engine open(raw, NULL) -> write sidecar -> render, no edit: sidecar equals the desktop's except import_timestamp,
#      render pixel-identical
#   3. engine open(raw, NULL) -> exposure edit -> write the first sidecar -> render: the sidecar is the default plus
#      exactly one exposure edit (independent oracle), nothing is written beside the RAW
#   4. desktop reload of the first sidecar renders pixel-identical to the engine render
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\darkdroid-host\darkdroid_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-no-sidecar\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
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

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $case = @($inventory.cases | Where-Object id -eq $id)[0]
        $rawLocal = Join-Path $local $case.rawPath
        $rawHash = Get-Sha256 $rawLocal
        if ($rawHash -ne $case.rawSha256) { throw "Fixture $id does not match fixtures.json" }
        $name = Split-Path -Leaf $case.rawPath
        $dir = Join-Path $run $id; [void](New-Item -ItemType Directory -Path $dir)
        $env:OMP_NUM_THREADS = if (@('canon-cr2-masks-7894', 'canon-cr2-masks-8136') -contains $id) { '1' } else { $null }
        if ($null -eq $env:OMP_NUM_THREADS) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue }

        # 1. desktop default
        $desktop = Join-Path $dir 'desktop-default'; [void](New-Item -ItemType Directory -Path $desktop)
        Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $desktop $name)
        Invoke-DesktopRender $desktop $name $null
        $desktopXmp = Join-Path $desktop "$name.xmp"
        if (-not (Test-Path -LiteralPath $desktopXmp)) { throw 'darktable did not create a default sidecar' }

        # 2. engine default, no edit; the RAW is alone in its folder
        $inputs = Join-Path $dir 'inputs'; [void](New-Item -ItemType Directory -Path $inputs)
        Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $inputs $name)
        $before = @(Get-ChildItem $inputs | ForEach-Object { "$($_.Name) $($_.Length)" })
        $a = Join-Path $dir 'engine-default'; [void](New-Item -ItemType Directory -Path $a)
        Invoke-Probe $a (Join-Path $inputs $name) @()
        Set-ImportTimestamp $desktopXmp (Join-Path $dir 'desktop-normalized.xmp')
        Set-ImportTimestamp (Join-Path $a 'sidecar.xmp') (Join-Path $dir 'default-normalized.xmp')
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') (Join-Path $dir 'desktop-normalized.xmp') (Join-Path $dir 'default-normalized.xmp') | Out-Null
        $defaultEqualsDesktop = ($LASTEXITCODE -eq 0)
        $defaultRender = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $desktop 'render.png') -Second (Join-Path $a 'render.png')

        # 3. first edit on a RAW without sidecar
        $paramsFile = Join-Path $dir 'exposure.bin'
        & $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') (Join-Path $a 'sidecar.xmp') exposure $paramsFile --priority 0 | Out-Null
        $b = Join-Path $dir 'engine-edit'; [void](New-Item -ItemType Directory -Path $b)
        Invoke-Probe $b (Join-Path $inputs $name) @('exposure', $paramsFile, '0')
        Set-ImportTimestamp (Join-Path $b 'sidecar.xmp') (Join-Path $dir 'edit-normalized.xmp')
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') (Join-Path $dir 'default-normalized.xmp') (Join-Path $dir 'edit-normalized.xmp') `
            --edit-operation exposure --edit-params $paramsFile --instance-priority 0 | Out-Null
        $editIsDefaultPlusOne = ($LASTEXITCODE -eq 0)
        $editEffect = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $a 'render.png') -Second (Join-Path $b 'render.png')

        # 4. desktop reload of the first sidecar
        $reload = Join-Path $dir 'desktop-reload'; [void](New-Item -ItemType Directory -Path $reload)
        Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $reload $name)
        Copy-Item -LiteralPath (Join-Path $b 'sidecar.xmp') -Destination (Join-Path $reload 'first.xmp')
        Invoke-DesktopRender $reload $name 'first.xmp'
        $reloadVsEngine = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $b 'render.png') -Second (Join-Path $reload 'render.png')

        # 5. the darkroom prototype's edits in one save: exposure (existing instance), local contrast and sharpen (modules
        #    the default history does not contain: switched on by their first edit)
        $lcFile = Join-Path $dir 'bilat.bin'; $sharpFile = Join-Path $dir 'sharpen.bin'
        & $python -B -c "import struct,sys; open(sys.argv[1],'wb').write(struct.pack('<Ifffff',1,0.5,0.5,0.75,0.5,0)[:20]); open(sys.argv[2],'wb').write(struct.pack('<fff',2.0,0.8,0.5))" $lcFile $sharpFile
        $c = Join-Path $dir 'engine-darkroom'; [void](New-Item -ItemType Directory -Path $c)
        Invoke-Probe $c (Join-Path $inputs $name) @('exposure', $paramsFile, '0', 'bilat', $lcFile, '0', 'sharpen', $sharpFile, '0')
        Set-ImportTimestamp (Join-Path $c 'sidecar.xmp') (Join-Path $dir 'darkroom-normalized.xmp')
        $specs = @(
            @{ operation = 'exposure'; params = $paramsFile; priority = 0 },
            @{ operation = 'bilat'; params = $lcFile; priority = 0; new = $true; modversion = 3 },
            @{ operation = 'sharpen'; params = $sharpFile; priority = 0; new = $true; modversion = 1 })
        $specFile = Join-Path $dir 'edits.json'
        ConvertTo-Json -InputObject $specs -Depth 4 | Set-Content -LiteralPath $specFile -Encoding UTF8
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') (Join-Path $dir 'default-normalized.xmp') (Join-Path $dir 'darkroom-normalized.xmp') --edits-json $specFile | Out-Null
        $darkroomIsDefaultPlusThree = ($LASTEXITCODE -eq 0)
        $darkroomEffect = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $b 'render.png') -Second (Join-Path $c 'render.png')
        $reload2 = Join-Path $dir 'desktop-reload-darkroom'; [void](New-Item -ItemType Directory -Path $reload2)
        Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $reload2 $name)
        Copy-Item -LiteralPath (Join-Path $c 'sidecar.xmp') -Destination (Join-Path $reload2 'first.xmp')
        Invoke-DesktopRender $reload2 $name 'first.xmp'
        $darkroomReload = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First (Join-Path $c 'render.png') -Second (Join-Path $reload2 'render.png')

        $after = @(Get-ChildItem $inputs | ForEach-Object { "$($_.Name) $($_.Length)" })
        $entry = [ordered]@{
            id = $id
            defaultSidecarEqualsDesktop = $defaultEqualsDesktop
            defaultRenderIdenticalToDesktop = ($defaultRender.changedSamples -eq 0)
            firstSidecarIsDefaultPlusOneEdit = $editIsDefaultPlusOne
            editChangesPixels = ($editEffect.changedSamples -gt 0)
            desktopReloadIdenticalToEngine = ($reloadVsEngine.changedSamples -eq 0)
            darkroomSidecarIsDefaultPlusThreeEdits = $darkroomIsDefaultPlusThree
            darkroomEditsChangePixels = ($darkroomEffect.changedSamples -gt 0)
            darkroomDesktopReloadIdenticalToEngine = ($darkroomReload.changedSamples -eq 0)
            nothingWrittenBesideRaw = (($before -join '|') -eq ($after -join '|')) -and ((Get-Sha256 (Join-Path $inputs $name)) -eq $rawHash)
            fixtureUnchanged = ((Get-Sha256 $rawLocal) -eq $case.rawSha256)
            metrics = [ordered]@{ defaultRender = $defaultRender; editEffect = $editEffect; reload = $reloadVsEngine; darkroomEffect = $darkroomEffect; darkroomReload = $darkroomReload }
        }
        $results += $entry
        $flags = $entry.GetEnumerator() | Where-Object { $_.Value -is [bool] }
        Write-Host ("{0}: {1}" -f $id, (($flags | ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' '))
    }
} finally {
    $env:PATH = $oldPath
    if ($null -eq $oldThreads) { Remove-Item env:OMP_NUM_THREADS -ErrorAction SilentlyContinue } else { $env:OMP_NUM_THREADS = $oldThreads }
}
$results | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
$failed = @($results | ForEach-Object { $_.GetEnumerator() | Where-Object { $_.Value -is [bool] -and -not $_.Value } })
if ($failed.Count) { throw 'At least one no-sidecar check failed' }
