param(
    [Parameter(Mandatory = $true)]
    [string]$DarktableCli
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$localRoot = Join-Path $root 'compatibility\local'
$sourceInventory = Get-Content -Raw (Join-Path $root 'compatibility\fixtures.json')
$directory = Join-Path $localRoot ('guard-tests\' + [Guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $directory)
$results = @()
foreach ($name in @('missing-sidecar', 'hash-mismatch', 'required-companion', 'path-escape')) {
    $inventory = $sourceInventory | ConvertFrom-Json
    $fixture = $inventory.cases | Where-Object { $_.id -eq 'canon-cr2-sample1' }
    switch ($name) {
        'missing-sidecar' { $fixture.xmpPath = 'intentionally-missing.xmp'; $expected = 'Missing asset:' }
        'hash-mismatch' { $fixture.xmpSha256 = '0' * 64; $expected = 'Fixture hashes do not match' }
        'required-companion' { $fixture.companions = @('intentionally-missing.dtdata'); $expected = 'Companion-file fixtures are not supported' }
        'path-escape' { $fixture.xmpPath = '..\..\docs\sample1.cr2.xmp'; $expected = 'Fixture path escapes' }
    }
    $manifest = Join-Path $directory ($name + '.json')
    $inventory | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $manifest -Encoding UTF8
    $rejected = $false
    try {
        & (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli $DarktableCli `
            -FixtureId $fixture.id -InventoryPath $manifest
    } catch {
        if (-not $_.Exception.Message.StartsWith($expected)) { throw }
        $rejected = $true
        $results += [ordered]@{ case = $name; rejected = $true; message = $_.Exception.Message }
    }
    if (-not $rejected) { throw "Guard unexpectedly accepted $name" }
}
$source = ($sourceInventory | ConvertFrom-Json).cases | Where-Object { $_.id -eq 'canon-cr2-sample1' }
foreach ($kind in @('raw', 'xmp')) {
    $path = Join-Path $localRoot $source.($kind + 'Path')
    if ((Get-FileHash -LiteralPath $path).Hash.ToLowerInvariant() -ne $source.($kind + 'Sha256')) {
        throw 'Input changed during guard tests'
    }
}
[ordered]@{
    scope = 'Reference-runner preflight guards only, not native unsupported-history validation.'
    inputsUnchanged = $true
    results = $results
} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $directory 'results.json') -Encoding UTF8
Write-Output "All four preflight guards rejected invalid fixtures: $directory"
