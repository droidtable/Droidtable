param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string[]]$FixtureIds = @('canon-cr2-sample1', 'canon-cr2-masks-8136')
)

# Rotate and perspective's desktop structure space (protocol 25): dd_host_ashift_points and dd_host_ashift_input build
# desktop's preview pipe (the F mipmap, DT_DEV_PIXELPIPE_PREVIEW, scale 1) for the current history, where ashift.c keeps
# its saved lines (_draw_save_lines_to_params / _draw_retrieve_lines_from_params) and its line-detection buffer (g->buf).
# Checks per fixture, with its sidecar:
# - the ashift input fits the F mipmap box (1440 x 900, darktable's default highres_preview_mip off);
# - TO_PARAMS then FROM_PARAMS gives the input fractions back (desktop's save/retrieve round trip);
# - without a distorting module before ashift besides rawprepare (sample1), the stored reference is the input shifted by
#   rawprepare's crop: a constant offset, the input size apart;
# - the input file has the "DDAI" header, the input's size and finite, not constant values;
# - the normal preview after the two calls is byte-identical to the one before (the extra pipe leaves no state behind).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-ashift-structure\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
$keys = 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_ASHIFT', 'DD_PROBE_WORKFLOW'
$savedEnv = @{}
foreach ($key in $keys) { $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
$env:OMP_NUM_THREADS = '1'
$fractions = @(0.2, 0.2, 0.8, 0.8, 0, 0, 1, 1, 0.5, 0.5, 0.1, 0.9)

$results = @()
try {
    foreach ($id in $FixtureIds) {
        $fixture = @($inventory.cases | Where-Object id -eq $id)
        $raw = Join-Path $local $fixture.rawPath
        $xmp = Join-Path $local $fixture.xmpPath
        $dir = Join-Path $run $id
        [void](New-Item -ItemType Directory -Path (Join-Path $dir 'work'))
        $copy = Join-Path $dir (Split-Path -Leaf $raw)
        Copy-Item -LiteralPath $raw -Destination $copy
        $env:DD_PROBE_SIDECAR = $xmp; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = ''
        $env:DD_PROBE_ASHIFT = '0:' + (($fractions | ForEach-Object { $_.ToString([Globalization.CultureInfo]::InvariantCulture) }) -join ',')
        $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        $out = & $probe (Join-Path $HostRoot 'install\share\darktable') (Join-Path $HostRoot 'install\lib\darktable') (Join-Path $dir 'work') $copy '512' 2>&1 | ForEach-Object { "$_" }
        $code = $LASTEXITCODE
        $ErrorActionPreference = $old
        Remove-Item -LiteralPath $copy
        [IO.File]::WriteAllText((Join-Path $dir 'probe.log'), ($out -join "`n"))
        if ($code -ne 0) { throw "Probe failed ($code); see $dir\probe.log" }
        $work = Join-Path $dir 'work'
        $lines = Get-Content (Join-Path $work 'ashift-points.txt')
        $inv = [Globalization.CultureInfo]::InvariantCulture
        $iw = [double]::Parse($lines[0], $inv); $ih = [double]::Parse($lines[1], $inv)
        $pairs = @($lines | Select-Object -Skip 2 | ForEach-Object { , ($_ -split ' ' | ForEach-Object { [double]::Parse($_, $inv) }) })
        $worst = 0.0
        for ($k = 0; $k -lt $pairs.Count; $k++) {
            $dx = [math]::Abs($pairs[$k][2] - $fractions[2 * $k]) * $iw
            $dy = [math]::Abs($pairs[$k][3] - $fractions[2 * $k + 1]) * $ih
            $worst = [math]::Max($worst, [math]::Max($dx, $dy))
        }
        # points 2 and 3 are the input's corners (0, 0) and (1, 1)
        $spanX = $pairs[3][0] - $pairs[2][0]; $spanY = $pairs[3][1] - $pairs[2][1]
        $info = Get-Content (Join-Path $work 'ashift-input.txt') | ForEach-Object { [double]::Parse($_, $inv) }
        $bin = [IO.File]::ReadAllBytes((Join-Path $work 'ashift-input.bin'))
        $bw = [BitConverter]::ToInt32($bin, 8); $bh = [BitConverter]::ToInt32($bin, 12)
        $count = 4 * $bw * $bh
        $finite = $true; $min = [double]::MaxValue; $max = [double]::MinValue
        for ($i = 0; $i -lt $count; $i += 97) {
            $v = [BitConverter]::ToSingle($bin, 16 + 4 * $i)
            if ([single]::IsNaN($v) -or [single]::IsInfinity($v)) { $finite = $false }
            $min = [math]::Min($min, $v); $max = [math]::Max($max, $v)
        }
        $before = Get-FileHash (Join-Path $work 'preview-repeat.png')
        $after = Get-FileHash (Join-Path $work 'preview-after-ashift.png')
        $entry = [ordered]@{
            id = $id
            inputWidth = $iw; inputHeight = $ih; worstRoundTripPx = $worst; spanX = $spanX; spanY = $spanY
            fitsPreviewMip = ($iw -le 1440 -and $ih -le 900 -and ($iw -ge 1300 -or $ih -ge 800))
            roundTrip = $worst -lt $(if ($id -eq 'canon-cr2-sample1') { 0.01 } else { 0.5 })
            rawprepareOnlyIsAShift = $id -ne 'canon-cr2-sample1' -or ([math]::Abs($spanX - $iw) -lt 1e-3 -and [math]::Abs($spanY - $ih) -lt 1e-3 -and $pairs[2][0] -ge 0 -and $pairs[2][1] -ge 0)
            inputHeader = [BitConverter]::ToUInt32($bin, 0) -eq 0x49414444 -and [BitConverter]::ToUInt32($bin, 4) -eq 1
            inputSize = $bw -eq $iw -and $bh -eq $ih -and $info[0] -eq $iw -and $info[1] -eq $ih -and $bin.Length -eq 16 + 4 * $count -and $info[4] -eq 1
            inputValues = $finite -and $max -gt $min
            previewUnaffected = $before.Hash -eq $after.Hash
        }
        $results += $entry
        Write-Host ("{0}: {1}x{2} worst {3:N4} px; {4}" -f $id, $iw, $ih, $worst, (($entry.GetEnumerator() | Where-Object { $_.Value -is [bool] } |
            ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
    }
} finally {
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $run 'results.json') -Encoding utf8
$failed = @($results | Where-Object { $r = $_; @($r.Keys | Where-Object { $r[$_] -is [bool] -and -not $r[$_] }).Count -gt 0 })
if ($failed.Count -gt 0) { throw "Ashift structure proof failed; see $run" }
Write-Host "ALL PASS ($run)"
