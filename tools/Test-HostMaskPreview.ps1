param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-masks-7894', 'canon-cr2-masks-8136', 'canon-cr2-sample1'),
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Exact mask preview (Roadmap_mask.md M5, protocol 10): dd_host_render_mask renders a module instance's
# mask as the preview PNG through darktable's own "show mask" path (request_mask_display), so drawn forms,
# the parametric blendif, combine modes, opacity and mask blur/feathering are all included.
# Per fixture: the mask of a drawn-mask instance must be a non-trivial region, a parametric-only instance
# must produce a non-binary ramp, the render is deterministic (repeat byte-identical), and rejection runs
# fail closed (unknown instance, non-blending module). The RAW and the opened sidecar stay untouched.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-mask-preview\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_MASK_PREVIEW', 'DD_PROBE_MASK_DISPLAY') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
$script:failures = 0

function Invoke-Native([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File
    $info.Arguments = ($Arguments | ForEach-Object { '"' + (($_ -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }) -join ' '
    $info.WorkingDirectory = $Work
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

function Invoke-NativeExpectFail([string]$File, [string[]]$Arguments, [string]$Work, [string]$Log) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $File
    $info.Arguments = ($Arguments | ForEach-Object { '"' + (($_ -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }) -join ' '
    $info.WorkingDirectory = $Work
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $p = New-Object System.Diagnostics.Process; $p.StartInfo = $info
    try {
        [void]$p.Start()
        $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
        $p.WaitForExit()
        [IO.File]::WriteAllText($Log, $out.Result + "`n" + $err.Result)
        return @{ code = $p.ExitCode; log = ($out.Result + "`n" + $err.Result) }
    } finally { $p.Dispose() }
}

function Check([bool]$Cond, [string]$What) {
    if ($Cond) { Write-Host "  PASS $What" }
    else { Write-Host "  FAIL $What"; $script:failures++ }
}

# One mask-preview run: open the fixture with its sidecar, render the mask of OPERATION:PRIORITY.
function Test-MaskPreview([hashtable]$Fx, [string]$Id, [string]$Name, [string]$Operation, [int]$Priority, [string[]]$ExtraArgs, [string]$Area, [string]$Ramp, [string]$Display = '') {
    $work = Join-Path $run "$Id-$Name"
    [void](New-Item -ItemType Directory -Path $work)
    $env:DD_PROBE_SIDECAR = $Fx.xmp
    $env:DD_PROBE_MASK_PREVIEW = "$Operation`:$Priority"
    $env:DD_PROBE_WORKFLOW = $Workflow
    # previews on: the probe renders the mask twice and a normal preview after it on the same warm pipe
    $env:DD_PROBE_PREVIEW = '1'
    # protocol 16: non-empty Display sets DD_PROBE_MASK_DISPLAY (dt_dev_pixelpipe_display_mask_t bits);
    # the channel view renders through gamma.c like desktop's 'c' over a blendif slider
    if ($Display) { $env:DD_PROBE_MASK_DISPLAY = $Display } else { $env:DD_PROBE_MASK_DISPLAY = '' }
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $Fx.raw, "$Dimension") + $ExtraArgs
    Invoke-Native $probe $args $work (Join-Path $work 'probe.log')
    $png = Join-Path $work "mask-preview-$Operation-$Priority.png"
    Check (Test-Path $png) "$($Id)/$($Name): mask PNG written"
    if (Test-Path $png) {
        # a plain mask render is the mask itself as gray (the app tints it), so its area and parametric ramp
        # are checked; the channel view is gamma's false-color image, so only non-emptiness there.
        # Area 'MIN-MAX' bounds the fraction of mask=1 pixels, '0' leaves it open; Ramp is the minimum fraction
        # of pixels strictly between 0 and 1.
        $areaArgs = if (-not $Display -and $Area -match '^([0-9.]+)-([0-9.]+)$') { @($Matches[1], $Matches[2]) } else { @('0', '1') }
        $rampArg = if ($Display) { '0' } else { $Ramp }
        $check = & $python (Join-Path $root 'tools\check_mask_preview.py') $png --expect-area $areaArgs[0] $areaArgs[1] --expect-ramp $rampArg
        $code = $LASTEXITCODE
        Write-Host "  $check"
        Check ($code -eq 0) "$($Id)/$($Name): mask statistics ($Area ramp=$Ramp)"
        # the mask must survive a second render on the warm cache, and the normal preview after the mask
        # renders must equal the one before (no mask-display data left in the preview cache)
        $again = Join-Path $work "mask-preview-$Operation-$Priority-again.png"
        & $python (Join-Path $root 'tools\check_mask_preview.py') $png --compare $again | Out-Host
        Check ($LASTEXITCODE -eq 0) "$($Id)/$($Name): mask render identical on the warm cache"
        & $python (Join-Path $root 'tools\check_mask_preview.py') (Join-Path $work 'preview-after-mask.png') --compare (Join-Path $work 'preview-repeat.png') | Out-Host
        Check ($LASTEXITCODE -eq 0) "$($Id)/$($Name): normal preview after the mask render is unchanged"
        # the mask render must NOT be the plain image (that was the dd.36 bug: request_mask_display was
        # ignored headless, so the "mask" PNG was the photo and the app tinted the whole image yellow)
        $render = Join-Path $work 'render.png'
        if (Test-Path $render) {
            & $python (Join-Path $root 'tools\check_mask_preview.py') $png --compare $render | Out-Host
            Check ($LASTEXITCODE -ne 0) "$($Id)/$($Name): mask render differs from the plain render"
            # the mask render must have the preview's geometry (crop/lens applied), else the overlay
            # would be scaled wrong and show cropped-out parts / misaligned mask
            & $python (Join-Path $root 'tools\check_mask_preview.py') $png --same-size-as $render | Out-Host
            Check ($LASTEXITCODE -eq 0) "$($Id)/$($Name): mask render has the same size as the plain render"
        }
    }
    return $png
}

function Test-MaskPreviewReject([hashtable]$Fx, [string]$Id, [string]$Name, [string]$Operation, [int]$Priority, [string]$Needle) {
    $work = Join-Path $run "$Id-$Name"
    [void](New-Item -ItemType Directory -Path $work)
    $env:DD_PROBE_SIDECAR = $Fx.xmp
    $env:DD_PROBE_MASK_PREVIEW = "$Operation`:$Priority"
    $env:DD_PROBE_WORKFLOW = $Workflow
    $args = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $work, $Fx.raw, "$Dimension")
    $r = Invoke-NativeExpectFail $probe $args $work (Join-Path $work 'probe.log')
    Check ($r.code -ne 0) "$($Id)/$($Name): probe exits non-zero"
    Check ($r.log -match [regex]::Escape($Needle)) "$($Id)/$($Name): message contains '$Needle'"
}

try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        if ($fixture.Count -ne 1) { throw "Unknown fixture: $id" }
        $fixture = $fixture[0]
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        # sample1's fixture sidecar is a plain history; the docs copy of the same RAW carries the drawn masks
        if ($id -eq 'canon-cr2-sample1') { $xmp = Join-Path $root 'docs\sample1.cr2.xmp' }
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) { throw "Fixture hash mismatch: $id" }
        $rawHashBefore = (Get-FileHash $raw -Algorithm SHA256).Hash
        $xmpHashBefore = (Get-FileHash $xmp -Algorithm SHA256).Hash
        $fx = @{ id = $id; raw = $raw; xmp = $xmp }
        Write-Host "fixture $id"

        if ($id -eq 'canon-cr2-masks-7894') {
            # exposure priority 1 carries the drawn brush group 1792591814
            $a = Test-MaskPreview $fx $id 'drawn-exposure1' 'exposure' 1 @() '0.001-0.9' '0'
            $b = Test-MaskPreview $fx $id 'drawn-exposure1-repeat' 'exposure' 1 @() '0.001-0.9' '0'
            if ((Test-Path $a) -and (Test-Path $b)) {
                & $python (Join-Path $root 'tools\check_mask_preview.py') $a --compare $b | Out-Host
                Check ($LASTEXITCODE -eq 0) "$($id): mask render is pixel-identical on repeat"
            }
        }
        if ($id -eq 'canon-cr2-masks-8136') {
            # exposure priority 1: drawn ellipse (group 1792589427); exposure priority 3: drawn + parametric
            Test-MaskPreview $fx $id 'drawn-exposure1' 'exposure' 1 @() '0.0005-0.9' '0'
            Test-MaskPreview $fx $id 'drawn-parametric-exposure3' 'exposure' 3 @() '0' '0.001'
        }
        if ($id -eq 'canon-cr2-sample1') {
            # toneequal priority 0: drawn circle + parametric; exposure priority 1: parametric only (blendif 0x400)
            Test-MaskPreview $fx $id 'drawn-parametric-toneequal' 'toneequal' 0 @() '0.001-0.9' '0.001'
            $yellow = Test-MaskPreview $fx $id 'parametric-only-exposure1' 'exposure' 1 @() '0' '0.05'
            # protocol 16: the blendif channel view ('c' over the ramp slider) — DISPLAY_CHANNEL|DISPLAY_L = 0xA
            $channel = Test-MaskPreview $fx $id 'channel-L-exposure1' 'exposure' 1 @() '0' '0' '0xA'
            if ((Test-Path $channel) -and (Test-Path $yellow)) {
                & $python (Join-Path $root 'tools\check_mask_preview.py') $channel --compare $yellow | Out-Host
                Check ($LASTEXITCODE -ne 0) "$($id): channel view differs from the yellow mask"
            }
        }

        # rejection probes: unknown instance and a module without blending support fail closed
        Test-MaskPreviewReject $fx $id 'reject-unknown-instance' 'nosuchop' 0 'No such module instance'
        Test-MaskPreviewReject $fx $id 'reject-no-blending' 'flip' 0 'cannot carry a mask'

        Check ((Get-FileHash $raw -Algorithm SHA256).Hash -eq $rawHashBefore) "$($id): RAW untouched"
        Check ((Get-FileHash $xmp -Algorithm SHA256).Hash -eq $xmpHashBefore) "$($id): opened sidecar untouched"
    }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}

if ($script:failures -gt 0) { Write-Host "FAILED: $script:failures check(s); run dir $run"; exit 1 }
Write-Host "ALL PASS; run dir $run"
