param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$PackageDirectory
)

# Step 2g: publish the engine package as a GitHub release asset on the darktable
# fork, attached to the engine tag it was built from (docs/darktable-fork.md).
# Uses the GitHub login stored in git's credential manager.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$pin = (Get-Content (Join-Path $root 'compatibility\darktable-target.json') -Raw | ConvertFrom-Json).engineSource
$dir = if ($PackageDirectory) { $PackageDirectory } else { Join-Path $HostRoot 'packages' }
$name = "darkdroid-engine-$($pin.engineVersion)-arm64-v8a"
$zip = Join-Path $dir "$name.zip"
$manifestPath = Join-Path $dir "$name\manifest.json"
$sourceZip = Join-Path $dir "$name-darkdroid-source.zip"
foreach ($p in @($zip, "$zip.sha256", $manifestPath, $sourceZip)) { if (-not (Test-Path -LiteralPath $p)) { throw "Missing $p; run New-EnginePackage.ps1" } }
$manifest = Get-Content $manifestPath -Raw | ConvertFrom-Json
$expected = ((Get-Content "$zip.sha256") -split '\s+')[0]
if ((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant() -ne $expected) { throw "$zip does not match its .sha256" }
if ($manifest.engineSource.commit -ne $pin.commit -or $manifest.engineSource.status -ne 'published') { throw 'Package was not built from the current published pin' }
if ($manifest.darkdroid.dirty) { throw 'Package was built from a dirty Darkdroid tree; commit, push and repackage' }
$old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
$onRemote = & git -C $root branch -r --contains $manifest.darkdroid.commit 2>$null
$ErrorActionPreference = $old
if (-not $onRemote) { throw "Darkdroid commit $($manifest.darkdroid.commit) is not pushed" }

$credential = "protocol=https`nhost=github.com`n`n" | git credential fill
$token = (($credential | Select-String '^password=').Line).Substring(9)
$headers = @{ Authorization = "Bearer $token"; Accept = 'application/vnd.github+json'; 'X-GitHub-Api-Version' = '2022-11-28'; 'User-Agent' = 'darkdroid' }
[Net.ServicePointManager]::SecurityProtocol = 'Tls12'
$repo = ($pin.repository -replace '^https://github.com/', '')
$api = "https://api.github.com/repos/$repo"

$body = @"
Prebuilt Android arm64-v8a (API 35) engine for Darkdroid: the GTK-free darktable engine from tag ``$($pin.tag)``
(darktable $($pin.upstreamBaseTag) plus the Darkdroid patch queue), all 93 processing modules, the PNG format,
the dependency libraries, and the darktable and Lensfun data files.

- darktable version string: ``$($manifest.darktablePackageVersion)``
- Darkdroid commit: $($manifest.darkdroid.commit)
- vcpkg commit: $($manifest.vcpkgCommit), Android NDK $($manifest.ndkVersion)
- SHA-256: ``$expected``

Corresponding source: the darktable engine is this tag; the Darkdroid parts (host adapter, build scripts, vcpkg
manifest and overlay ports) are in ``$name-darkdroid-source.zip`` below. ``SOURCES.md`` and ``licenses/`` inside the
archive list every component and its license.
This is a development build for the Darkdroid app, not a darktable release.
"@
try { $release = Invoke-RestMethod -Uri "$api/releases/tags/$($pin.tag)" -Headers $headers }
catch { $release = $null }
$payload = @{ tag_name = $pin.tag; name = "Darkdroid engine $($pin.engineVersion)"; body = $body; prerelease = $true } | ConvertTo-Json
if ($release) { $release = Invoke-RestMethod -Method Patch -Uri "$api/releases/$($release.id)" -Headers $headers -Body $payload -ContentType 'application/json' }
else { $release = Invoke-RestMethod -Method Post -Uri "$api/releases" -Headers $headers -Body $payload -ContentType 'application/json' }

foreach ($asset in @(@{ path = $zip; type = 'application/zip' }, @{ path = "$zip.sha256"; type = 'text/plain' },
                     @{ path = $sourceZip; type = 'application/zip' },
                     @{ path = $manifestPath; type = 'application/json'; name = "$name.manifest.json" })) {
    $assetName = if ($asset.name) { $asset.name } else { Split-Path -Leaf $asset.path }
    foreach ($existing in @($release.assets | Where-Object name -eq $assetName)) {
        Invoke-RestMethod -Method Delete -Uri "$api/releases/assets/$($existing.id)" -Headers $headers | Out-Null
    }
    $uploaded = Invoke-RestMethod -Method Post -Headers $headers -ContentType $asset.type -InFile $asset.path `
        -Uri "https://uploads.github.com/repos/$repo/releases/$($release.id)/assets?name=$([uri]::EscapeDataString($assetName))"
    Write-Host ("uploaded {0} ({1:N1} MB)" -f $uploaded.name, ($uploaded.size / 1MB))
}
Write-Host "Release: $($release.html_url)"
