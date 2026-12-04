param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [int]$Dimension = 1024,
    [ValidateSet('scene-referred (sigmoid)', 'scene-referred (filmic)', 'scene-referred (AgX)', 'display-referred (legacy)', 'none')]
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Module focus (protocol 18, dd_host_set_focus / dd_host_focus_frame): desktop's dev->gui_module for the preview.
# With retouch in focus, darktable skips the later cropping/decoration modules (dt_iop_module_is_skipped), so the
# retouch editor sees and maps the whole image. Per fixture, a plain and a focused probe run of the same sidecar:
#  - canon-cr2-masks-8136 (cropped): the focused pipe is larger, the focus frame is the crop inside it, and the plain
#    grid equals the focused grid mapped through the frame (geometry and frame agree)
#  - canon-cr2-masks-7894 (no crop): nothing changes (same size, unit-square frame, identical grid)
#  - both: after clearing the focus the preview equals the plain one (no focused cache lines left), the HQ render
#    (export path) is unaffected, a missing instance is refused, the RAW and the sidecar stay untouched
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-focus\\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW', 'DD_PROBE_MASK_GEOMETRY', 'DD_PROBE_FOCUS') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
$script:failures = 0

function Invoke-Probe([string]$Work, [string]$Raw) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $probe
    $arguments = @((Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\lib\darktable'), $Work, $Raw, "$Dimension")
    $info.Arguments = ($arguments | ForEach-Object { '"' + (($_ -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }) -join ' '
    $info.WorkingDirectory = $Work
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $p = New-Object System.Diagnostics.Process; $p.StartInfo = $info
    try {
        [void]$p.Start()
        $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
        $p.WaitForExit()
        $log = $out.Result + "`n" + $err.Result
        [IO.File]::WriteAllText((Join-Path $Work 'probe.log'), $log)
        return @{ code = $p.ExitCode; log = $log }
    } finally { $p.Dispose() }
}

function Check([bool]$Cond, [string]$What) {
    if ($Cond) { Write-Host "  PASS $What" }
    else { Write-Host "  FAIL $What"; $script:failures++ }
}

function Same-Pixels([string]$A, [string]$B) {
    & $python (Join-Path $root 'tools\check_mask_preview.py') $A --compare $B | Out-Host
    return $LASTEXITCODE -eq 0
}

$cases = @(
    @{ id = 'canon-cr2-masks-8136'; focus = 'retouch:0'; mode = '--expect-hidden' },
    @{ id = 'canon-cr2-masks-7894'; focus = 'retouch:0'; mode = '--expect-unchanged' }
)
try {
    foreach ($case in $cases) {
        $fixture = @($inventory.cases | Where-Object id -eq $case.id)[0]
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        if ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -ne $fixture.rawSha256) { throw "Fixture hash mismatch: $($case.id)" }
        $xmpBefore = (Get-FileHash $xmp -Algorithm SHA256).Hash
        Write-Host "fixture $($case.id) focus $($case.focus)"
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow; $env:DD_PROBE_MASK_GEOMETRY = '9'

        $plain = Join-Path $run "$($case.id)-plain"; [void](New-Item -ItemType Directory -Path $plain)
        $env:DD_PROBE_FOCUS = ''
        Check ((Invoke-Probe $plain $raw).code -eq 0) "$($case.id): plain probe"

        $focused = Join-Path $run "$($case.id)-focus"; [void](New-Item -ItemType Directory -Path $focused)
        $env:DD_PROBE_FOCUS = $case.focus
        Check ((Invoke-Probe $focused $raw).code -eq 0) "$($case.id): focused probe"

        & $python (Join-Path $root 'tools\check_focus.py') $plain $focused $case.mode | Out-Host
        Check ($LASTEXITCODE -eq 0) "$($case.id): geometry and focus frame ($($case.mode))"
        Check (Same-Pixels (Join-Path $focused 'preview-unfocused.png') (Join-Path $plain 'preview-0.png')) "$($case.id): preview after clearing the focus equals the plain preview"
        Check (Same-Pixels (Join-Path $focused 'render.png') (Join-Path $plain 'render.png')) "$($case.id): HQ render unaffected by the focus"
        if ($case.mode -eq '--expect-hidden') {
            Check (-not (Same-Pixels (Join-Path $focused 'preview-0.png') (Join-Path $plain 'preview-0.png'))) "$($case.id): the focused preview differs (crop skipped)"
        }

        $missing = Join-Path $run "$($case.id)-missing"; [void](New-Item -ItemType Directory -Path $missing)
        $env:DD_PROBE_FOCUS = 'retouch:7'
        $r = Invoke-Probe $missing $raw
        Check (($r.code -ne 0) -and ($r.log -match 'No such module instance')) "$($case.id): a missing instance is refused"

        Check ((Get-FileHash $raw -Algorithm SHA256).Hash.ToLowerInvariant() -eq $fixture.rawSha256) "$($case.id): RAW untouched"
        Check ((Get-FileHash $xmp -Algorithm SHA256).Hash -eq $xmpBefore) "$($case.id): sidecar untouched"
    }
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}

if ($script:failures -gt 0) { Write-Host "FAILED: $script:failures check(s); run dir $run"; exit 1 }
Write-Host "ALL PASS; run dir $run"
