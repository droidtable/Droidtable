param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    # CC0 CR3 samples from raw.pixls.us (droidtable-build\fixtures-cc0\SOURCE.txt) plus the private CR2 fixtures
    [string[]]$Files = @()
)

# dd_host_embedded_preview (issue #5) on the Windows host: for every file the engine's preview must be byte-identical
# to the largest preview the exiv2 command-line tool extracts (darktable's dt_exif_get_thumbnail takes the largest of
# Exiv2::PreviewManager's list), and its orientation must equal the file's Exif.Image.Orientation tag (1 when absent
# or out of range is not covered by these fixtures). Exit code 0 only when every file passes.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $Files.Count) {
    $Files = @(
        (Join-Path $HostRoot 'fixtures-cc0\Canon_EOS_R6_RAW.CR3'), (Join-Path $HostRoot 'fixtures-cc0\Canon_EOS_R6_CRAW.CR3'),
        (Join-Path $HostRoot 'fixtures-cc0\Canon_EOS_R10_portrait.CR3'),
        (Join-Path $root 'docs\IMG_7894.CR2'), (Join-Path $root 'docs\sample1.cr2')
    )
}
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_preview_probe.exe'
$exiv2 = Join-Path $HostRoot 'msys64\ucrt64\bin\exiv2.exe'
foreach ($p in @($probe, $exiv2)) { if (-not (Test-Path -LiteralPath $p)) { throw "Missing $p (tools\Build-HostAdapter.ps1)" } }
$run = Join-Path $root ('compatibility\local\host-preview\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run -Force)
$oldPath = $env:PATH
$env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$oldPath"
$failed = 0
try {
    $i = 0
    foreach ($file in $Files) {
        $i++
        $workspace = Join-Path $run "probe-$i"; [void](New-Item -ItemType Directory -Path $workspace)
        $out = & $probe (Join-Path $HostRoot 'install\share\darktable') (Join-Path $HostRoot 'install\lib\darktable') $workspace $file 2>&1 |
            ForEach-Object { "$_" }
        $out | Set-Content (Join-Path $workspace 'probe.log') -Encoding UTF8
        $orientation = ($out | Select-String 'orientation=(\d+)' | Select-Object -First 1).Matches.Groups[1].Value
        $previews = @(& $exiv2 -pp $file 2>$null | Select-String '^Preview (\d+)')
        $reference = Join-Path $run "exiv2-$i"; [void](New-Item -ItemType Directory -Path $reference)
        & $exiv2 "-ep$($previews.Count)" -l $reference $file 2>&1 | Out-Null
        $extracted = Get-ChildItem $reference -File | Select-Object -First 1
        $tag = "$(& $exiv2 -K Exif.Image.Orientation -Pv $file 2>$null)".Trim()
        $preview = Join-Path $workspace 'preview.jpg'
        $identical = $extracted -and (Test-Path -LiteralPath $preview) -and
            (Get-FileHash -LiteralPath $extracted.FullName).Hash -eq (Get-FileHash -LiteralPath $preview).Hash
        $expected = if ($tag) { $tag } else { '0' }
        $ok = $identical -and $orientation -eq $expected
        if (-not $ok) { $failed++ }
        '{0}: {1} (preview identical={2}, orientation {3}, tag {4}, exiv2 previews {5})' -f
            (Split-Path -Leaf $file), $(if ($ok) { 'PASS' } else { 'FAIL' }), [bool]$identical, $orientation, $expected, $previews.Count
    }
} finally { $env:PATH = $oldPath }
"Results: $run"
if ($failed) { throw "$failed file(s) failed" }
