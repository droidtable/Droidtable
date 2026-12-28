param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$Raw = (Join-Path (Split-Path -Parent $PSScriptRoot) 'docs\IMG_8136.CR2'),
    [string]$Workflow = 'scene-referred (sigmoid)'
)

# Rating and color labels through an engine edit save (issue #6): a sidecar carrying xmp:Rating and
# darktable:colorlabels as the app writes them gets one exposure edit from the host; the staged candidate must
# keep both, and equal the opened sidecar plus exactly that edit (XMP oracle). Needs the private fixture next to
# its XMP (docs/IMG_8136.CR2 by default).
$ErrorActionPreference = 'Stop'
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$xmp = "$Raw.xmp"
foreach ($f in $Raw, $xmp, $probe) { if (-not (Test-Path -LiteralPath $f)) { throw "Missing: $f" } }
$work = Join-Path ([IO.Path]::GetTempPath()) ('dd-colorlabels-' + [Guid]::NewGuid().ToString('N'))
$engine = Join-Path $work 'engine'
[void](New-Item -ItemType Directory -Path $engine)
$savedEnv = @{}
foreach ($key in 'PATH', 'OMP_NUM_THREADS', 'DD_PROBE_SIDECAR', 'DD_PROBE_PREVIEW', 'DD_PROBE_WORKFLOW') {
    $savedEnv[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
try {
    $env:PATH = "$(Join-Path $HostRoot 'install\bin');$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:PATH"
    $env:OMP_NUM_THREADS = '1'
    # the shape SidecarLabels.write produces: the rating attribute, a sorted colorlabels sequence
    $text = (Get-Content -LiteralPath $xmp -Raw) -replace 'xmp:Rating="[^"]*"', 'xmp:Rating="4"'
    $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $block = "$nl   <darktable:colorlabels>$nl    <rdf:Seq>$nl     <rdf:li>2</rdf:li>$nl     <rdf:li>4</rdf:li>$nl    </rdf:Seq>$nl   </darktable:colorlabels>"
    $text = ([regex]'(<rdf:Description[^>]*darktable:xmp_version="5"[^>]*>)').Replace($text, "`$1$block", 1)
    $labelled = Join-Path $work 'labelled.xmp'
    [IO.File]::WriteAllText($labelled, $text)
    $params = New-Object byte[] 28
    [Array]::Copy([BitConverter]::GetBytes([single]1.0), 0, $params, 8, 4)
    $edit = Join-Path $work 'exposure.bin'
    [IO.File]::WriteAllBytes($edit, $params)

    $env:DD_PROBE_SIDECAR = $labelled; $env:DD_PROBE_PREVIEW = '1'; $env:DD_PROBE_WORKFLOW = $Workflow
    Push-Location $engine
    try {
        & $probe (Join-Path $HostRoot 'install\share\darktable') (Join-Path $HostRoot 'install\lib\darktable') $engine $Raw 512 exposure $edit 0 *> probe.log
        if ($LASTEXITCODE -ne 0) { throw "Probe failed ($LASTEXITCODE); see $engine\probe.log" }
    } finally { Pop-Location }

    $candidate = Get-Content -LiteralPath (Join-Path $engine 'sidecar-1.xmp') -Raw
    $keepsRating = $candidate -match 'xmp:Rating="4"'
    $keepsColors = $candidate -match '(?s)<darktable:colorlabels>\s*<rdf:Seq>\s*<rdf:li>2</rdf:li>\s*<rdf:li>4</rdf:li>\s*</rdf:Seq>'
    $spec = Join-Path $work 'spec.json'
    ConvertTo-Json -InputObject @(@{ operation = 'exposure'; priority = 0; params = $edit; enabled = $true }) |
        Set-Content -LiteralPath $spec -Encoding UTF8
    & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') $labelled (Join-Path $engine 'sidecar-1.xmp') --edits-json $spec | Out-Null
    $semantic = $LASTEXITCODE -eq 0
    Write-Host ("keepsRating={0} keepsColorLabels={1} onlyTheEdit={2}" -f $keepsRating, $keepsColors, $semantic)
    if (-not ($keepsRating -and $keepsColors -and $semantic)) { throw "Color label proof failed; see $work" }
    Remove-Item -LiteralPath $work -Recurse -Force
} finally {
    foreach ($key in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($key, $savedEnv[$key], 'Process') }
}
