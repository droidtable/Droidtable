param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$FixtureId = 'canon-cr2-sample1',
    [int]$Dimension = 512
)

# Issue #7 host proof for the lighttable copy/paste edit (one photo to one photo). The app's paste is the pure
# Kotlin transform SidecarModules.pasteHistory (run here via the :app:runPasteHistoryHost Gradle task). This script
# proves on the Windows host, with desktop darktable 5.6.2 as the reader:
#   1. OVERWRITE onto an edited sidecar: the pasted XMP is semantically the source's history (XMP oracle) and
#      desktop renders it pixel-identical to the source sidecar on the same RAW
#   2. OVERWRITE onto a sidecar-less photo's default (the app's adopt-default path): same two proofs
#   3. APPEND onto an edited sidecar: every source history item is present with identical params, the dest-only
#      module (bilat) is merged in, history is renumbered; desktop loads the pasted XMP and its render differs
#      from both the source-only and the dest-only render
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$probe = Join-Path $HostRoot 'build\droidtable-host\droidtable_host_default_probe.exe'
$cli = Join-Path $HostRoot 'install\bin\darktable-cli.exe'
$gradlew = Join-Path $root 'gradlew.bat'
$local = Join-Path $root 'compatibility\local'
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$run = Join-Path $local ('host-paste-history\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $run)
if (-not (Test-Path -LiteralPath $probe)) { throw 'Build the host adapter first (tools\Build-HostAdapter.ps1)' }
$oldPath = $env:PATH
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
function Invoke-Paste([string]$Source, [string]$Dest, [string]$Mode, [string]$Out) {
    # the app's transform, run on the JVM (absolute paths: the task's working dir is the :app project)
    $args = @(':app:runPasteHistoryHost', "-PpSource=$Source", "-PpDest=$Dest", "-PpMode=$Mode", "-PpOut=$Out", '-q')
    $code = Invoke-Native $gradlew $args $root (Join-Path $run "gradle-paste-$Mode.log")
    if ($code -ne 0 -or -not (Test-Path -LiteralPath $Out)) { throw "runPasteHistoryHost failed ($Mode): $(Get-Content (Join-Path $run "gradle-paste-$Mode.log") -Raw)" }
}
function Set-Normalized([string]$Path, [string]$Destination) {
    # the attributes pasteHistory deliberately keeps from the destination (timestamps, cache hashes): they must not
    # count when proving that the pasted history equals the source's
    $text = [IO.File]::ReadAllText($Path)
    foreach ($attr in 'import_timestamp', 'change_timestamp', 'export_timestamp', 'print_timestamp') {
        $text = [regex]::Replace($text, ('darktable:' + $attr + '="[^"]*"'), ('darktable:' + $attr + '="0"'))
    }
    $zeros = [string]::new('0', 32)
    foreach ($attr in 'history_basic_hash', 'history_auto_hash', 'history_current_hash') {
        $text = [regex]::Replace($text, ('darktable:' + $attr + '="[^"]*"'), ('darktable:' + $attr + '="' + $zeros + '"'))
    }
    [IO.File]::WriteAllText($Destination, $text, (New-Object Text.UTF8Encoding $false))
}

$results = [ordered]@{}
try {
    $case = @($inventory.cases | Where-Object id -eq $FixtureId)[0]
    $rawLocal = Join-Path $local $case.rawPath
    if ((Get-Sha256 $rawLocal) -ne $case.rawSha256) { throw "Fixture $FixtureId does not match fixtures.json" }
    $name = Split-Path -Leaf $case.rawPath
    $sourceXmpLocal = Join-Path $local $case.xmpPath

    # source: the fixture RAW with its fixture sidecar; desktop render of the copied edit on this RAW
    $src = Join-Path $run 'src'; [void](New-Item -ItemType Directory -Path $src)
    Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $src $name)
    Copy-Item -LiteralPath $sourceXmpLocal -Destination (Join-Path $src "$name.xmp")
    Invoke-DesktopRender $src $name "$name.xmp"
    $renderSrc = Join-Path $src 'render.png'

    # dest: the same RAW with a different edit — a changed exposure plus a bilat instance (a module the source
    # history does not contain), written by the engine probe onto a default sidecar
    $inputs = Join-Path $run 'inputs'; [void](New-Item -ItemType Directory -Path $inputs)
    Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $inputs $name)
    $paramsFile = Join-Path $run 'exposure.bin'
    & $python -B (Join-Path $PSScriptRoot 'prepare_host_edit_params.py') $sourceXmpLocal exposure $paramsFile --priority 0 | Out-Null
    $lcFile = Join-Path $run 'bilat.bin'
    & $python -B -c "import struct,sys; open(sys.argv[1],'wb').write(struct.pack('<Ifffff',1,0.5,0.5,0.75,0.5,0)[:20])" $lcFile
    $destWork = Join-Path $run 'dest-edited'; [void](New-Item -ItemType Directory -Path $destWork)
    Invoke-Probe $destWork (Join-Path $inputs $name) @('exposure', $paramsFile, '0', 'bilat', $lcFile, '0')
    $destXmp = Join-Path $destWork 'sidecar.xmp'
    $destRender = Join-Path $run 'dest-render'; [void](New-Item -ItemType Directory -Path $destRender)
    Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $destRender $name)
    Copy-Item -LiteralPath $destXmp -Destination (Join-Path $destRender "$name.xmp")
    Invoke-DesktopRender $destRender $name "$name.xmp"
    $renderDest = Join-Path $destRender 'render.png'

    # destDefault: the same RAW with the engine's untouched default sidecar (the app's adopt-default paste path)
    $defaultWork = Join-Path $run 'dest-default'; [void](New-Item -ItemType Directory -Path $defaultWork)
    Invoke-Probe $defaultWork (Join-Path $inputs $name) @()
    $defaultXmp = Join-Path $defaultWork 'sidecar.xmp'

    # the app's transform, both modes
    $pastedOverwrite = Join-Path $run 'pasted-overwrite.xmp'
    $pastedAppend = Join-Path $run 'pasted-append.xmp'
    $pastedDefault = Join-Path $run 'pasted-default.xmp'
    Invoke-Paste (Join-Path $src "$name.xmp") $destXmp 'OVERWRITE' $pastedOverwrite
    Invoke-Paste (Join-Path $src "$name.xmp") $destXmp 'APPEND' $pastedAppend
    Invoke-Paste (Join-Path $src "$name.xmp") $defaultXmp 'OVERWRITE' $pastedDefault

    # XMP oracle: OVERWRITE (both destinations) must be semantically the source sidecar
    Set-Normalized (Join-Path $src "$name.xmp") (Join-Path $run 'src-normalized.xmp')
    foreach ($m in 'overwrite', 'default') {
        Set-Normalized (Join-Path $run "pasted-$m.xmp") (Join-Path $run "pasted-$m-normalized.xmp")
        & $python -B (Join-Path $PSScriptRoot 'compare_xmp_semantics.py') (Join-Path $run 'src-normalized.xmp') (Join-Path $run "pasted-$m-normalized.xmp") | Out-Null
        $results."overwrite${m}EqualsSourceHistory" = ($LASTEXITCODE -eq 0)
    }

    # XMP oracle for APPEND: every source item present with identical params/blend, dest-only bilat merged in,
    # history renumbered from 0, history_end consistent, iop_order covers every item
    $appendCheck = Join-Path $run 'append_check.py'
    @'
import sys, xml.etree.ElementTree as ET
DT = "{http://darktable.sf.net/}"
RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"
def history(path):
    d = ET.parse(path).getroot().find(f".//{RDF}Description[@{DT}xmp_version]")
    seq = d.find(f"{DT}history/{RDF}Seq")
    items = [{k.split("}")[-1]: v for k, v in i.attrib.items()} for i in seq]
    return d, items
src_d, src = history(sys.argv[1])
p_d, pasted = history(sys.argv[2])
dest_d, dest = history(sys.argv[3])
def fail(msg): print("APPEND-CHECK FAIL: " + msg); sys.exit(1)
if int(p_d.get(DT + "history_end")) != len(pasted): fail("history_end != item count")
if [i["num"] for i in pasted] != [str(n) for n in range(len(pasted))]: fail("nums not renumbered from 0")
src_keys = {(i["operation"], i["multi_priority"]): i for i in src}
for key, item in src_keys.items():
    matches = [p for p in pasted if (p["operation"], p["multi_priority"]) == key]
    if not matches: fail(f"source item {key} missing")
    if matches[-1]["params"] != item["params"] or matches[-1]["blendop_params"] != item["blendop_params"]:
        fail(f"source item {key} params changed")
dest_only = [i for i in dest if (i["operation"], i["multi_priority"]) not in src_keys]
for item in dest_only:
    matches = [p for p in pasted if (p["operation"], p["multi_priority"]) == (item["operation"], item["multi_priority"])]
    if not matches: fail(f"dest-only item {item['operation']} missing")
    if matches[-1]["params"] != item["params"]: fail(f"dest-only item {item['operation']} params changed")
if not any(p["operation"] == "bilat" for p in pasted): fail("bilat was not merged in")
# iop_order_list only exists for a custom module order (iop_order_version 0); standard-order sidecars (version 4+)
# carry no list — the history order alone defines it
order = p_d.get(DT + "iop_order_list")
if order:
    for p in pasted:
        if f"{p['operation']},{p['multi_priority']}" not in order: fail(f"iop_order_list misses {p['operation']}")
print("APPEND-CHECK OK: %d items" % len(pasted))
'@ | Set-Content -LiteralPath $appendCheck -Encoding UTF8
    & $python -B $appendCheck (Join-Path $src "$name.xmp") $pastedAppend $destXmp | Out-Null
    $results['appendMergesSourceAndDest'] = ($LASTEXITCODE -eq 0)

    # pixel proofs: desktop darktable loads each app-written XMP
    foreach ($m in 'overwrite', 'append', 'default') {
        $dir = Join-Path $run "reload-$m"; [void](New-Item -ItemType Directory -Path $dir)
        Copy-Item -LiteralPath $rawLocal -Destination (Join-Path $dir $name)
        Copy-Item -LiteralPath (Join-Path $run "pasted-$m.xmp") -Destination (Join-Path $dir "$name.xmp")
        Invoke-DesktopRender $dir $name "$name.xmp"
        $vsSrc = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $renderSrc -Second (Join-Path $dir 'render.png')
        $results."reload${m}VsSourceChangedSamples" = $vsSrc.changedSamples
        if ($m -eq 'append') {
            $vsDest = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') -First $renderDest -Second (Join-Path $dir 'render.png')
            $results.'reloadAppendVsDestChangedSamples' = $vsDest.changedSamples
        }
    }
    $results['overwriteRenderPixelIdenticalToSource'] = ($results['reloadoverwriteVsSourceChangedSamples'] -eq 0)
    $results['overwriteOntoDefaultPixelIdenticalToSource'] = ($results['reloaddefaultVsSourceChangedSamples'] -eq 0)
    $results['appendRenderDiffersFromSource'] = ($results['reloadappendVsSourceChangedSamples'] -gt 0)
    $results['appendRenderDiffersFromDest'] = ($results['reloadAppendVsDestChangedSamples'] -gt 0)
    $results['fixtureUnchanged'] = ((Get-Sha256 $rawLocal) -eq $case.rawSha256)

    $flags = $results.GetEnumerator() | Where-Object { $_.Value -is [bool] }
    Write-Host (($flags | ForEach-Object { "$($_.Key)=$(if ($_.Value) { 'PASS' } else { 'FAIL' })" }) -join ' ')
    Write-Host "metrics: overwrite-vs-src changedSamples=$($results['reloadoverwriteVsSourceChangedSamples']), default-vs-src=$($results['reloaddefaultVsSourceChangedSamples']), append-vs-src=$($results['reloadappendVsSourceChangedSamples']), append-vs-dest=$($results['reloadAppendVsDestChangedSamples'])"
} finally {
    $env:PATH = $oldPath
}
$results | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
Write-Host "Results: $run"
$failed = @($results.GetEnumerator() | Where-Object { $_.Value -is [bool] -and -not $_.Value })
if ($failed.Count) { throw "At least one paste-history check failed: $($failed.Key -join ', ')" }
