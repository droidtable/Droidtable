param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$EngineBuildDirectory,
    [string]$DesktopInstallDirectory
)

# Compares module versions, params layouts and introspected defaults between the
# engine-only plugin set and a desktop install. Exits non-zero on any difference
# in the processing modules present in both, or on processing modules missing
# from the engine build.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $EngineBuildDirectory) { $EngineBuildDirectory = Join-Path $HostRoot 'build-2d' }
if (-not $DesktopInstallDirectory) { $DesktopInstallDirectory = Join-Path $HostRoot 'install' }
$ucrt = Join-Path $HostRoot 'msys64\ucrt64\bin'
$out = Join-Path $root ('compatibility\local\module-signatures\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
[void](New-Item -ItemType Directory -Path $out)
$exe = Join-Path $out 'module_signature.exe'
$oldPath = $env:PATH
try {
    $env:PATH = "$ucrt;$env:PATH"
    & (Join-Path $ucrt 'gcc.exe') -O1 -o $exe (Join-Path $PSScriptRoot 'module-signature\module_signature.c')
    if ($LASTEXITCODE -ne 0) { throw 'Failed to build module_signature' }
} finally { $env:PATH = $oldPath }

function Get-Signature([string]$PluginRoot, [string]$Bin, [string]$Name) {
    $files = @(Get-ChildItem -LiteralPath $PluginRoot -Filter '*.dll' | Sort-Object Name | ForEach-Object FullName)
    $oldPath = $env:PATH
    try {
        $env:PATH = "$Bin;$ucrt;$env:SystemRoot\System32;$env:SystemRoot"
        $text = & $exe @files
        if ($LASTEXITCODE -ne 0) { throw "module_signature failed for $Name" }
    } finally { $env:PATH = $oldPath }
    $text | Set-Content (Join-Path $out "$Name.txt") -Encoding UTF8
    $text
}
function Split-Modules([string[]]$Lines) {
    $map = [ordered]@{}; $current = $null
    foreach ($line in $Lines) {
        if ($line -match '^module (\S+)') { $current = $Matches[1]; $map[$current] = New-Object Collections.Generic.List[string] }
        if ($current) { $map[$current].Add($line) }
    }
    $map
}

$engine = Split-Modules (Get-Signature (Join-Path $EngineBuildDirectory 'lib\darktable\plugins') `
    (Join-Path $EngineBuildDirectory 'bin') 'engine')
$desktop = Split-Modules (Get-Signature (Join-Path $DesktopInstallDirectory 'lib\darktable\plugins') `
    (Join-Path $DesktopInstallDirectory 'bin') 'desktop')

$missing = @($desktop.Keys | Where-Object { -not $engine.Contains($_) })
$extra = @($engine.Keys | Where-Object { -not $desktop.Contains($_) })
$different = @(foreach ($name in $desktop.Keys) {
    if ($engine.Contains($name) -and (($engine[$name] -join "`n") -ne ($desktop[$name] -join "`n"))) { $name }
})
$fieldCount = ($engine.Values | ForEach-Object { $_ } | Where-Object { $_ -like '  field *' }).Count
$result = [ordered]@{
    engineModules = $engine.Count; desktopModules = $desktop.Count
    comparedFields = $fieldCount
    missingFromEngine = $missing; extraInEngine = $extra; differing = $different
    output = $out
}
$result | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $out 'result.json') -Encoding UTF8
$result
if ($missing.Count -or $extra.Count -or $different.Count) { throw "Module signatures differ; see $out" }
