param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$NdkVersion = '29.0.14206865',
    # vcpkg binary cache (zip per package and ABI hash). Copy this directory to
    # another machine with the same vcpkg commit, NDK and MSYS2 toolchain to
    # skip the dependency build there (about 4 hours cold, 1.5 minutes cached).
    [string]$BinaryCache
)

# Step 2f: build the engine's third-party libraries for Android with vcpkg.
# Target: arm64-android-darkdroid (shared, API 35). Host tools: MSYS2 MinGW-UCRT
# (no Visual Studio required). Overlay ports in native\android\ports adjust upstream ports
# (lensfun: upstream marks it '!arm' although its portfile disables SSE on non-x64).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$manifest = Join-Path $root 'native\android'
$vcpkg = Join-Path $HostRoot 'vcpkg\vcpkg.exe'
$ndk = Join-Path $HostRoot "android-sdk\ndk\$NdkVersion"
$install = Join-Path $HostRoot 'android-deps'
$triplets = Join-Path $manifest 'triplets'
$ports = Join-Path $manifest 'ports'
$log = Join-Path $HostRoot 'evidence\android-deps-build.log'
foreach ($path in @($vcpkg, $ndk)) { if (-not (Test-Path -LiteralPath $path)) { throw "Missing: $path" } }

$saved = @{ PATH = $env:PATH; ANDROID_NDK_HOME = $env:ANDROID_NDK_HOME; VCPKG_ROOT = $env:VCPKG_ROOT
            VCPKG_DEFAULT_HOST_TRIPLET = $env:VCPKG_DEFAULT_HOST_TRIPLET; VCPKG_DISABLE_METRICS = $env:VCPKG_DISABLE_METRICS
            VCPKG_BINARY_SOURCES = $env:VCPKG_BINARY_SOURCES }
if (-not $BinaryCache) { $BinaryCache = Join-Path $HostRoot 'vcpkg-binary-cache' }
[void](New-Item -ItemType Directory -Path $BinaryCache -Force)
try {
    $env:VCPKG_BINARY_SOURCES = "clear;files,$BinaryCache,readwrite"
    $env:ANDROID_NDK_HOME = $ndk
    $env:VCPKG_ROOT = Split-Path -Parent $vcpkg
    $env:VCPKG_DEFAULT_HOST_TRIPLET = 'x64-mingw-dynamic'
    $env:VCPKG_DISABLE_METRICS = '1'
    # MinGW-UCRT compilers for vcpkg host tools only
    $env:PATH = "$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\WindowsPowerShell\v1.0"
    & $vcpkg install --triplet arm64-android-darkdroid --host-triplet x64-mingw-dynamic `
        --x-manifest-root=$manifest "--overlay-triplets=$triplets" "--overlay-ports=$ports" `
        --x-install-root=$install --clean-after-build *> $log
    $code = $LASTEXITCODE
} finally {
    foreach ($k in $saved.Keys) {
        if ($null -eq $saved[$k]) { Remove-Item "env:$k" -ErrorAction SilentlyContinue }
        else { Set-Item "env:$k" $saved[$k] }
    }
}
Get-Content $log -Tail 15
if ($code -ne 0) { throw "vcpkg failed ($code); see $log" }
# meson records build-machine library directories as RUNPATH; vcpkg cleans
# them only on Linux hosts. Strip them so no consumer ships a D:/ path.
& (Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe') (Join-Path $PSScriptRoot 'android\strip_elf_runpath.py') (Join-Path $install 'arm64-android-darkdroid\lib')
if ($LASTEXITCODE -ne 0) { throw 'Stripping RUNPATH entries failed' }
Write-Host "Android dependencies installed: $install\arm64-android-darkdroid"
