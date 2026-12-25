param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build',
    [string]$NdkVersion = '29.0.14206865',
    [string]$BuildDirectory,
    [string]$OutputDirectory,
    # package a pin that is not (yet) on the fork; for local experiments only
    [switch]$AllowUnpublished,
    # keep debug information and static symbol tables in the packaged libraries
    [switch]$NoStrip,
    [switch]$SkipBuild,
    # the droidtable/droidtable-dependency-sources release that holds the dependency source archives
    [string]$DependencySources = 'https://github.com/droidtable/droidtable-dependency-sources/releases/tag/sources-0.1.0'
)

# Step 2g: build the versioned Android engine package from the pinned fork
# commit (docs/darktable-fork.md). The package is self-contained: engine,
# modules, dependency closure, C++/OpenMP runtimes, resources and a manifest
# with SHA-256 hashes. Its layout matches the device staging tree used by
# Test-AndroidEngine.ps1 (lib/, lib/darktable/plugins/, bin/, share/).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = Get-Content (Join-Path $root 'compatibility\darktable-target.json') -Raw | ConvertFrom-Json
$pin = $target.engineSource
$source = Join-Path $HostRoot 'source-darktable-2d'
$build = if ($BuildDirectory) { $BuildDirectory } else { Join-Path $HostRoot 'build-android' }
$out = if ($OutputDirectory) { $OutputDirectory } else { Join-Path $HostRoot 'packages' }
$deps = Join-Path $HostRoot 'android-deps\arm64-android-droidtable\lib'
$prebuilt = Join-Path $HostRoot "android-sdk\ndk\$NdkVersion\toolchains\llvm\prebuilt\windows-x86_64"
$readelf = Join-Path $prebuilt 'bin\llvm-readelf.exe'
$apiLevel = 34
$name = "droidtable-engine-$($pin.engineVersion)-arm64-v8a"

function Invoke-Git([string]$Repo, [string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $r = & git -C $Repo @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "git $($Arguments -join ' ') failed in ${Repo}: $($r -join ' ')" }
    $r
}

# 1. The checkout must be exactly the pinned, tagged, clean commit.
$head = (Invoke-Git $source @('rev-parse', 'HEAD')) -join ''
if ($head -ne $pin.commit) { throw "Engine checkout is at $head, pin is $($pin.commit)" }
$tagCommit = (Invoke-Git $source @('rev-parse', "$($pin.tag)^{commit}")) -join ''
if ($tagCommit -ne $pin.commit) { throw "Tag $($pin.tag) points at $tagCommit, not the pinned commit" }
$baseCommit = (Invoke-Git $source @('rev-parse', "$($pin.upstreamBaseTag)^{commit}")) -join ''
if ($baseCommit -ne $pin.upstreamBaseCommit) { throw "Upstream base $($pin.upstreamBaseTag) is $baseCommit, pin says $($pin.upstreamBaseCommit)" }
$null = Invoke-Git $source @('merge-base', '--is-ancestor', $pin.upstreamBaseCommit, $pin.commit)
if (@(Invoke-Git $source @('status', '--porcelain', '--untracked-files=no')).Count) { throw "Engine checkout $source has uncommitted changes" }
# Published means the fork serves the tag at the pinned commit (GPL corresponding source).
$remoteTag = if ($pin.status -eq 'published') { (Invoke-Git $source @('ls-remote', "$($pin.repository).git", "refs/tags/$($pin.tag)^{}")) -join '' } else { '' }
$published = $remoteTag -match "^$($pin.commit)\s"
if ($pin.status -eq 'published' -and -not $published) { throw "Pin says published, but $($pin.repository) does not serve $($pin.tag) at $($pin.commit)" }
if (-not $published) {
    if (-not $AllowUnpublished) { throw "Engine pin is '$($pin.status)'; push it to the fork first or pass -AllowUnpublished" }
    Write-Warning "Engine pin is '$($pin.status)': this package is for local use only"
}

# 2. Build incrementally so the embedded version matches the pinned commit.
if (-not $SkipBuild) { & (Join-Path $PSScriptRoot 'Build-AndroidEngine.ps1') -HostRoot $HostRoot -NdkVersion $NdkVersion -BuildDirectory $build }
$versionLine = Select-String -Path (Join-Path $build 'bin\version_gen.c') -Pattern 'darktable_package_version\[\] = "([^"]+)"' | Select-Object -First 1
$packageVersion = $versionLine.Matches[0].Groups[1].Value
if ($packageVersion -notmatch [regex]::Escape($pin.commit.Substring(0, 10)) -or $packageVersion -match 'dirty') {
    throw "Build $build embeds version '$packageVersion', not the clean pinned commit; rebuild it"
}

# 3. Stage.
$stage = Join-Path $out $name
if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
foreach ($d in @('lib\darktable\plugins\imageio\format', 'bin', 'share')) { [void](New-Item -ItemType Directory -Path (Join-Path $stage $d) -Force) }
$lib = Join-Path $stage 'lib'
$excluded = @((Get-Content (Join-Path $root 'compatibility\engine-excluded-libraries.json') -Raw | ConvertFrom-Json).libraries)
Get-ChildItem $deps -Filter '*.so' -File | Where-Object { $excluded -notcontains $_.Name } | Copy-Item -Destination $lib
Copy-Item (Join-Path $build 'bin\libdarktable.so'), (Join-Path $build 'droidtable-host\libdroidtable_host.so'), (Join-Path $build 'droidtable-host\libdroidtable_jni.so') $lib
Copy-Item (Join-Path $prebuilt 'sysroot\usr\lib\aarch64-linux-android\libc++_shared.so') $lib
Get-ChildItem (Join-Path $prebuilt 'lib\clang') -Recurse -Filter 'libomp.so' | Where-Object FullName -match '\\aarch64\\' | Copy-Item -Destination $lib
Get-ChildItem (Join-Path $build 'lib\darktable\plugins') -Filter '*.so' -File | Copy-Item -Destination (Join-Path $stage 'lib\darktable\plugins')
Copy-Item (Join-Path $build 'lib\darktable\plugins\imageio\format\*.so') (Join-Path $stage 'lib\darktable\plugins\imageio\format')
Copy-Item (Join-Path $build 'droidtable-host\droidtable_host_smoke') (Join-Path $stage 'bin')
# The patch queue does not touch data/, so the 5.6.2 desktop install's resources are the engine's resources.
if (@(Invoke-Git $source @('diff', '--name-only', $pin.upstreamBaseCommit, $pin.commit, '--', 'data')).Count) { throw 'The patch queue changes data/; package resources from the engine build instead' }
Copy-Item (Join-Path $HostRoot 'install\share\darktable'), (Join-Path $HostRoot 'install\share\lensfun') (Join-Path $stage 'share') -Recurse

# Licenses and corresponding-source pointers: the package is distributable
# only together with these (GPL-3.0-or-later engine, LGPL/MIT/... dependencies).
$licenses = Join-Path $stage 'licenses'
foreach ($d in @('darktable', 'droidtable', 'dependencies', 'android-ndk')) { [void](New-Item -ItemType Directory -Path (Join-Path $licenses $d) -Force) }
Copy-Item (Join-Path $source 'LICENSE') (Join-Path $licenses 'darktable')
Copy-Item (Join-Path $root 'COPYING') (Join-Path $licenses 'droidtable')
$depShare = Join-Path (Split-Path -Parent $deps) 'share'
$vcpkgInfo = Join-Path (Split-Path -Parent (Split-Path -Parent $deps)) 'vcpkg\info'
# the install's lists carry the triplet name it was built with (arm64-android-darkdroid before the project rename);
# an empty match must fail, or the package silently ships without the dependency licenses
$lists = @(Get-ChildItem $vcpkgInfo -Filter '*_arm64-android-*.list')
if (-not $lists.Count) { throw "No arm64-android vcpkg package lists in $vcpkgInfo" }
foreach ($list in $lists) {
    $port = ($list.BaseName -split '_')[0]
    $copyright = Join-Path $depShare "$port\copyright"
    if (Test-Path -LiteralPath $copyright) {
        $dir = Join-Path $licenses "dependencies\$port"; [void](New-Item -ItemType Directory -Path $dir -Force)
        Copy-Item $copyright $dir
    } elseif (@(Get-Content $list.FullName | Where-Object { $_ -match '\.so$' }).Count) {
        throw "Dependency $port ships libraries but has no copyright file"
    }
}
$ndkRoot = Join-Path $HostRoot "android-sdk\ndk\$NdkVersion"
Copy-Item (Join-Path $ndkRoot 'NOTICE.toolchain') (Join-Path $licenses 'android-ndk')
Set-Content -LiteralPath (Join-Path $licenses 'lensfun-database.txt') -Encoding UTF8 -Value @(
    'share/lensfun contains the Lensfun lens database (version_1 format), taken from the MSYS2 lensfun package.',
    'The Lensfun database is licensed under the Creative Commons Attribution-ShareAlike 3.0 license:',
    'https://creativecommons.org/licenses/by-sa/3.0/  Source: https://github.com/lensfun/lensfun (data/db).')
$droidtableCommit = (Invoke-Git $root @('rev-parse', 'HEAD')) -join ''
$vcpkgCommit = (Invoke-Git (Join-Path $HostRoot 'vcpkg') @('rev-parse', 'HEAD')) -join ''
# The Droidtable repository is public (github.com/droidtable/Droidtable), so the repo at
# the packaged commit is the corresponding source; the Droidtable parts (host adapter,
# vcpkg manifest/triplet/overlay ports, build scripts) additionally ship as a source
# archive next to the package, taken from the committed tree.
$sourceZip = Join-Path $out "$name-droidtable-source.zip"
$old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
& git -C $root archive --format=zip --prefix="droidtable-$($droidtableCommit.Substring(0, 10))/" -o $sourceZip $droidtableCommit -- `
    COPYING native tools/Build-AndroidDeps.ps1 tools/Build-AndroidEngine.ps1 tools/New-EnginePackage.ps1 tools/android 2>&1 | Out-Null
$archiveCode = $LASTEXITCODE; $ErrorActionPreference = $old
if ($archiveCode -ne 0) { throw 'git archive of the Droidtable source failed' }
Set-Content -LiteralPath (Join-Path $stage 'SOURCES.md') -Encoding UTF8 -Value @(
    "# Corresponding source for $name", '',
    "- darktable engine (GPL-3.0-or-later): $($pin.repository)/tree/$($pin.tag) (commit $($pin.commit), based on darktable $($pin.upstreamBaseTag)).",
    "- Droidtable host adapter, build scripts, vcpkg manifest, triplet and overlay ports (GPL-3.0-or-later): https://github.com/droidtable/Droidtable/tree/$droidtableCommit, with $name-droidtable-source.zip published next to this package as a pinned archive of the same commit.",
    "- Dependency build recipes: https://github.com/microsoft/vcpkg/tree/$vcpkgCommit (ports), with the overlay ports above; each recipe names the upstream source archive it builds. The unmodified source archives, with SHA256SUMS, are mirrored at $DependencySources.",
    "- C++ runtime and OpenMP: Android NDK $NdkVersion (LLVM libc++ and libomp).",
    '- darktable data files in share/darktable come from the same darktable source; share/lensfun from Lensfun (see licenses/).',
    '', 'License texts are in licenses/.')

# 3b. Strip debug information and the static symbol table (dynamic symbols stay). The
# unstripped libraries remain in the build directory to symbolize backtraces; on the
# device they only cost download and storage size.
if (-not $NoStrip) {
    $strip = Join-Path $prebuilt 'bin\llvm-strip.exe'
    $before = (Get-ChildItem (Join-Path $stage 'lib'), (Join-Path $stage 'bin') -Recurse -File | Measure-Object Length -Sum).Sum
    foreach ($f in Get-ChildItem (Join-Path $stage 'lib'), (Join-Path $stage 'bin') -Recurse -File) {
        & $strip --strip-unneeded $f.FullName
        if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed for $($f.Name)" }
    }
    $after = (Get-ChildItem (Join-Path $stage 'lib'), (Join-Path $stage 'bin') -Recurse -File | Measure-Object Length -Sum).Sum
    Write-Host ("Stripped native files: {0:N0} MB -> {1:N0} MB" -f ($before / 1MB), ($after / 1MB))
}

# 4. ELF checks: AArch64, 16 KB LOAD alignment, dependency closure.
$system = @(Get-ChildItem (Join-Path $prebuilt "sysroot\usr\lib\aarch64-linux-android\$apiLevel") -Filter '*.so' | ForEach-Object Name)
$elves = @(Get-ChildItem (Join-Path $stage 'lib'), (Join-Path $stage 'bin') -Recurse -File)
$shipped = @($elves | ForEach-Object Name)
$problems = @()
foreach ($f in $elves) {
    $info = & $readelf -h -l -d --wide $f.FullName 2>&1 | ForEach-Object { "$_" }
    if (-not ($info -match 'Machine:\s+AArch64')) { $problems += "$($f.Name): not AArch64" }
    foreach ($load in @($info -match '^\s+LOAD\s')) {
        $align = [Convert]::ToInt64((($load -split '\s+')[-1]), 16)
        if ($align -lt 16384) { $problems += "$($f.Name): LOAD alignment $align" }
    }
    foreach ($needed in @($info | Select-String 'Shared library: \[([^\]]+)\]' | ForEach-Object { $_.Matches[0].Groups[1].Value })) {
        if ($shipped -notcontains $needed -and $system -notcontains $needed) { $problems += "$($f.Name): unresolved $needed" }
    }
    if ($info -match '\((RUNPATH|RPATH)\)') { $problems += "$($f.Name): has a RUNPATH/RPATH (run Build-AndroidDeps.ps1 or tools\android\strip_elf_runpath.py)" }
}
if ($problems.Count) { throw "ELF checks failed:`n$($problems -join "`n")" }

# 5. Manifest and archive.
$droidtableDirty = @(Invoke-Git $root @('status', '--porcelain', '--untracked-files=no')).Count -gt 0
$cache = Get-Content (Join-Path $build 'CMakeCache.txt')
$files = @(Get-ChildItem $stage -Recurse -File | Sort-Object FullName | ForEach-Object {
    [ordered]@{ path = $_.FullName.Substring($stage.Length + 1).Replace('\', '/'); size = $_.Length
                sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } })
$manifest = [ordered]@{
    schemaVersion = 1
    package = $name
    engineVersion = $pin.engineVersion
    darktablePackageVersion = $packageVersion
    engineSource = $pin
    droidtable = [ordered]@{ commit = $droidtableCommit; dirty = $droidtableDirty }
    vcpkgCommit = $vcpkgCommit
    ndkVersion = $NdkVersion
    abi = 'arm64-v8a'
    apiLevel = $apiLevel
    buildType = (($cache -match '^CMAKE_BUILD_TYPE:') -split '=', 2)[1]
    extraCompilerFlags = (($cache -match '^CMAKE_C_FLAGS:') -split '=', 2)[1]
    resources = 'share/darktable and share/lensfun from the darktable 5.6.2 desktop install (patch queue does not change data/)'
    licenses = 'licenses/ and SOURCES.md'
    elfChecks = [ordered]@{ files = $elves.Count; aarch64 = $true; minLoadAlignment = 16384; closureSatisfied = $true; noRunpath = $true }
    createdUtc = [DateTime]::UtcNow.ToString('o')
    files = $files
}
$manifest | ConvertTo-Json -Depth 6 | Set-Content (Join-Path $stage 'manifest.json') -Encoding UTF8
$zip = Join-Path $out "$name.zip"
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::CreateFromDirectory($stage, $zip, [IO.Compression.CompressionLevel]::Optimal, $false)
$hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
Set-Content -LiteralPath "$zip.sha256" -Value "$hash  $name.zip" -Encoding ASCII
Write-Host ("{0}: {1} files, {2:N0} MB zipped, {3} ELF files OK, sha256 {4}" -f $zip, $files.Count, ((Get-Item $zip).Length / 1MB), $elves.Count, $hash)
