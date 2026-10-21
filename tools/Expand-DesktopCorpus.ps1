param(
    [Parameter(Mandatory = $true)]
    [string]$DarktableCli,
    [string]$CorpusPath,
    [ValidateRange(1, 4096)]
    [int]$MaxDimension = 1024
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$localRoot = Join-Path $root 'compatibility\local'
$inventory = Get-Content -Raw (Join-Path $root 'compatibility\fixtures.json') | ConvertFrom-Json
$source = @($inventory.cases | Where-Object { $_.id -eq 'canon-cr2-sample1' })
if ($source.Count -ne 1) { throw 'Expected exactly one Canon source fixture' }
$source = $source[0]
$raw = Join-Path $localRoot $source.rawPath
$xmp = Join-Path $localRoot $source.xmpPath
foreach ($asset in @(@{ path = $raw; hash = $source.rawSha256 }, @{ path = $xmp; hash = $source.xmpSha256 })) {
    if ((Get-FileHash -LiteralPath $asset.path).Hash.ToLowerInvariant() -ne $asset.hash) {
        throw 'Source fixture hash mismatch'
    }
}
if ([string]::IsNullOrWhiteSpace($CorpusPath)) {
    $suite = Join-Path $localRoot ('corpora\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-' + [Guid]::NewGuid().ToString('N'))
    [void](New-Item -ItemType Directory -Path $suite)
} else {
    $suite = (Resolve-Path -LiteralPath $CorpusPath).Path
    if (-not $suite.StartsWith($localRoot + '\corpora\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Resume path must be inside the local corpora directory'
    }
}
if ([string]::IsNullOrWhiteSpace($CorpusPath)) {
$settings = New-Object Xml.XmlReaderSettings
$settings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
$settings.XmlResolver = $null
$reader = [Xml.XmlReader]::Create($xmp, $settings)
$document = New-Object Xml.XmlDocument
try { $document.Load($reader) } finally { $reader.Dispose() }
$dt = 'http://darktable.sf.net/'
$ns = New-Object Xml.XmlNamespaceManager($document.NameTable)
$ns.AddNamespace('dt', $dt)
$ns.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
$history = @($document.SelectNodes('//dt:history/rdf:Seq/rdf:li', $ns))
if ($history.Count -ne 11 -or $document.SelectSingleNode('//@dt:history_end', $ns).Value -ne '11') {
    throw 'This generator requires the verified 11-entry source history'
}
$operations = @('exposure', 'sigmoid', 'highlights', 'channelmixerrgb')
foreach ($operation in $operations) {
    if (@($history | Where-Object { $_.GetAttribute('operation', $dt) -eq $operation }).Count -ne 1) {
        throw "Expected one source history entry for $operation"
    }
}
$cases = @()
foreach ($index in 0..19) {
    $variant = $document.CloneNode($true)
    $variantHistory = @($variant.SelectNodes('//dt:history/rdf:Seq/rdf:li', $ns))
    $changes = @()
    if ($index -lt 16) {
        for ($bit = 0; $bit -lt $operations.Count; $bit++) {
            $enabled = [int](($index -band (1 -shl $bit)) -ne 0)
            $node = $variantHistory | Where-Object { $_.GetAttribute('operation', $dt) -eq $operations[$bit] }
            [void]$node.SetAttribute('enabled', $dt, "$enabled")
            $changes += "$($operations[$bit]).enabled=$enabled"
        }
    } else {
        $end = $index - 9
        $variant.SelectSingleNode('//@dt:history_end', $ns).Value = "$end"
        $changes += "history_end=$end"
    }
    # Cached history hashes belong to the original state, not the synthetic edit.
    foreach ($attribute in @($variant.SelectNodes('//@dt:history_auto_hash | //@dt:history_current_hash | //@dt:history_basic_hash', $ns))) {
        [void]$attribute.OwnerElement.RemoveAttributeNode($attribute)
    }
    $id = 'canon-history-{0:D2}' -f $index
    $variantPath = Join-Path $suite ($id + '.xmp')
    $variant.Save($variantPath)
    $cases += [ordered]@{
        id = $id
        status = 'available'
        coverage = @('synthetic-canon-history', 'native-xmp-import', 'preview-repeatability')
        expectedBehavior = 'desktop-render-repeatability-only'
        rawPath = $source.rawPath
        xmpPath = $variantPath.Substring($localRoot.Length + 1)
        rawSha256 = $source.rawSha256
        xmpSha256 = (Get-FileHash -LiteralPath $variantPath).Hash.ToLowerInvariant()
        createdWithVersion = $null
        provenance = 'Locally generated from the private supplied XMP; not a native-authored edit. No redistribution.'
        sourceFixture = $source.id
        changes = $changes
        companions = @()
    }
}
$manifestPath = Join-Path $suite 'fixtures.json'
[ordered]@{ schemaVersion = 1; localAssetRoot = 'local'; cases = $cases } |
    ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $manifestPath -Encoding UTF8
} else {
    $manifestPath = Join-Path $suite 'fixtures.json'
    $cases = @((Get-Content -Raw -LiteralPath $manifestPath | ConvertFrom-Json).cases)
    if ($cases.Count -ne 20) { throw 'Expected 20 corpus cases when resuming' }
}
$results = @()
if (-not [string]::IsNullOrWhiteSpace($CorpusPath)) {
    $results = @((Get-Content -Raw (Join-Path $suite 'results.json') | ConvertFrom-Json).results)
    foreach ($existing in $results) {
        $evidence = Get-Content -Raw (Join-Path (Join-Path $localRoot $existing.run) 'result.json') | ConvertFrom-Json
        if ($evidence.maxDimension -ne $MaxDimension -or $evidence.desktopVersion -ne '5.6.2') {
            throw 'Existing corpus evidence uses different render settings or desktop version'
        }
    }
}
try {
    foreach ($case in $cases) {
        if (@($results | Where-Object { $_.fixtureId -eq $case.id }).Count -gt 0) { continue }
        $run = & (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli $DarktableCli `
            -FixtureId $case.id -InventoryPath $manifestPath -MaxDimension $MaxDimension -RecordPixelDifferences
        $result = Get-Content -Raw (Join-Path $run 'result.json') | ConvertFrom-Json
        $results += [ordered]@{
            fixtureId = $case.id
            desktopVersion = $result.desktopVersion
            changes = $case.changes
            run = $run.Substring($localRoot.Length + 1)
            repeatablePixels = $result.repeatablePixels
            pixelError = $result.pixelError
            pixels = $result.renders[0].pixels
        }
        [ordered]@{
            manifest = 'fixtures.json'
            requestedCases = $cases.Count
            completedCases = $results.Count
            exactRepeatabilityFailures = @($results | Where-Object { -not $_.repeatablePixels }).Count
            results = $results
        } | ConvertTo-Json -Depth 9 | Set-Content -LiteralPath (Join-Path $suite 'results.json') -Encoding UTF8
    }
    $uniquePixels = @($results | ForEach-Object { $_.pixels.pixelSha256 } | Sort-Object -Unique).Count
    if ($uniquePixels -lt 2) { throw 'Corpus did not demonstrate any rendering change' }
    $failures = @($results | Where-Object { -not $_.repeatablePixels }).Count
    Write-Output "Corpus recorded: $suite ($($results.Count) cases, $uniquePixels distinct outputs, $failures exact-repeatability failures)"
} finally {
    if ((Get-FileHash -LiteralPath $raw).Hash.ToLowerInvariant() -ne $source.rawSha256 -or
        (Get-FileHash -LiteralPath $xmp).Hash.ToLowerInvariant() -ne $source.xmpSha256) {
        throw 'Original fixtures changed during corpus generation'
    }
}
