param(
    [Parameter(Mandatory = $true)]
    [string]$DarktableCli
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$localRoot = Join-Path $root 'compatibility\local'
$inventory = Get-Content -Raw (Join-Path $root 'compatibility\fixtures.json') | ConvertFrom-Json
$source = $inventory.cases | Where-Object { $_.id -eq 'canon-cr2-sample1' }
$xmp = Join-Path $localRoot $source.xmpPath
if ((Get-FileHash -LiteralPath $xmp).Hash.ToLowerInvariant() -ne $source.xmpSha256) {
    throw 'Source sidecar hash mismatch'
}
$directory = Join-Path $localRoot ('negative-history\' + [Guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $directory)
$results = @()
foreach ($name in @('unknown-module', 'future-parameter-version')) {
    $settings = New-Object Xml.XmlReaderSettings
    $settings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
    $settings.XmlResolver = $null
    $reader = [Xml.XmlReader]::Create($xmp, $settings)
    $document = New-Object Xml.XmlDocument
    try { $document.Load($reader) } finally { $reader.Dispose() }
    $ns = New-Object Xml.XmlNamespaceManager($document.NameTable)
    $ns.AddNamespace('dt', 'http://darktable.sf.net/')
    $ns.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
    $node = $document.SelectSingleNode('//dt:history/rdf:Seq/rdf:li[@dt:operation="exposure"]', $ns)
    if (-not $node) { throw 'Source exposure entry not found' }
    if ($name -eq 'unknown-module') {
        [void]$node.SetAttribute('operation', 'http://darktable.sf.net/', 'darkdroid_intentionally_unknown')
    } else {
        [void]$node.SetAttribute('modversion', 'http://darktable.sf.net/', '999999')
    }
    foreach ($attribute in @($document.SelectNodes('//@dt:history_auto_hash | //@dt:history_current_hash | //@dt:history_basic_hash', $ns))) {
        [void]$attribute.OwnerElement.RemoveAttributeNode($attribute)
    }
    $variant = Join-Path $directory ($name + '.xmp')
    $document.Save($variant)
    $case = [ordered]@{
        id = $name
        status = 'available'
        rawPath = $source.rawPath
        xmpPath = $variant.Substring($localRoot.Length + 1)
        rawSha256 = $source.rawSha256
        xmpSha256 = (Get-FileHash -LiteralPath $variant).Hash.ToLowerInvariant()
        companions = @()
    }
    $manifest = Join-Path $directory ($name + '.json')
    [ordered]@{ cases = @($case) } | ConvertTo-Json -Depth 6 |
        Set-Content -LiteralPath $manifest -Encoding UTF8
    $rejected = $false
    $run = $null
    $errorMessage = $null
    try {
        $run = & (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') -DarktableCli $DarktableCli `
            -FixtureId $name -InventoryPath $manifest -MaxDimension 1024 -RecordPixelDifferences
    } catch {
        if (-not $_.Exception.Message.StartsWith('darktable-cli exited with ')) { throw }
        $rejected = $true
        $errorMessage = $_.Exception.Message
    }
    $results += [ordered]@{
        case = $name
        rejectedWithNonzeroExit = $rejected
        run = $run
        error = $errorMessage
        requiredProductBehavior = 'Reject explicitly without overwriting input, even if desktop CLI exports.'
    }
    [ordered]@{ results = $results } | ConvertTo-Json -Depth 6 |
        Set-Content -LiteralPath (Join-Path $directory 'results.json') -Encoding UTF8
}
if ((Get-FileHash -LiteralPath $xmp).Hash.ToLowerInvariant() -ne $source.xmpSha256) {
    throw 'Source sidecar changed'
}
Write-Output "Native unsupported-history observations recorded: $directory"
