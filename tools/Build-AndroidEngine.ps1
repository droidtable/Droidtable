param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$NdkVersion = '29.0.14206865',
    [string]$CMakeVersion = '3.31.6',
    [string]$BuildDirectory,
    # extra C/C++ compiler flags, e.g. '-ffp-contract=off' for accuracy experiments
    [string]$ExtraFlags = '',
    [switch]$Reconfigure
)

# Step 2f: cross-build the GTK-free darktable engine (engine branch worktree)
# for Android arm64-v8a / API 35 against the vcpkg-built dependencies.
# Builds lib_darktable, all IOP plugins, the export formats (PNG, JPEG, TIFF, PDF, PPM, PFM) and the host smoke tool.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$source = Join-Path $HostRoot 'source-darkdroid-2d'
$build = if ($BuildDirectory) { $BuildDirectory } else { Join-Path $HostRoot 'build-android' }
$ndk = Join-Path $HostRoot "android-sdk\ndk\$NdkVersion"
$cmakeBin = Join-Path $HostRoot "android-sdk\cmake\$CMakeVersion\bin"
$vcpkgRoot = Join-Path $HostRoot 'vcpkg'
$installed = Join-Path $HostRoot 'android-deps'
$triplet = 'arm64-android-darkdroid'
$prefix = Join-Path $installed $triplet
$log = Join-Path $HostRoot ('evidence\android-engine-' + (Split-Path -Leaf $build) + '-build.log')
foreach ($path in @($source, $ndk, (Join-Path $prefix 'lib\pkgconfig'))) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Missing: $path (run Build-AndroidDeps.ps1 first)" }
}

$saved = @{ PATH = $env:PATH; PKG_CONFIG_LIBDIR = $env:PKG_CONFIG_LIBDIR; PKG_CONFIG_PATH = $env:PKG_CONFIG_PATH
            PKG_CONFIG_SYSROOT_DIR = $env:PKG_CONFIG_SYSROOT_DIR }
try {
    # cmake/ninja report progress on stderr, which Windows PowerShell turns into
    # terminating errors under 'Stop'; exit codes are checked explicitly instead.
    $ErrorActionPreference = 'Continue'
    # Host tools (perl, xsltproc, intltool-merge, msgfmt) from MSYS2; target
    # libraries only through pkg-config's LIBDIR so no Windows library leaks in.
    $env:PATH = "$cmakeBin;$(Join-Path $HostRoot 'msys64\ucrt64\bin');$(Join-Path $HostRoot 'msys64\usr\bin');$env:SystemRoot\System32;$env:SystemRoot"
    $env:PKG_CONFIG_LIBDIR = "$prefix\lib\pkgconfig;$prefix\share\pkgconfig"
    Remove-Item env:PKG_CONFIG_PATH -ErrorAction SilentlyContinue
    Remove-Item env:PKG_CONFIG_SYSROOT_DIR -ErrorAction SilentlyContinue
    if ($Reconfigure -and (Test-Path -LiteralPath $build)) { Remove-Item -LiteralPath $build -Recurse -Force }
    if (-not (Test-Path -LiteralPath (Join-Path $build 'CMakeCache.txt'))) {
        $options = @(
            '-G', 'Ninja', "-DCMAKE_MAKE_PROGRAM=$(Join-Path $cmakeBin 'ninja.exe')",
            "-DCMAKE_TOOLCHAIN_FILE=$(Join-Path $vcpkgRoot 'scripts\buildsystems\vcpkg.cmake')",
            "-DVCPKG_CHAINLOAD_TOOLCHAIN_FILE=$(Join-Path $ndk 'build\cmake\android.toolchain.cmake')",
            "-DVCPKG_TARGET_TRIPLET=$triplet", "-DVCPKG_INSTALLED_DIR=$installed", '-DVCPKG_MANIFEST_MODE=OFF',
            "-DVCPKG_OVERLAY_TRIPLETS=$(Join-Path $root 'native\android\triplets')",
            '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=android-35', '-DANDROID_STL=c++_shared',
            '-DCMAKE_BUILD_TYPE=Release', '-DBINARY_PACKAGE_BUILD=ON',
            "-DCMAKE_C_FLAGS=$ExtraFlags", "-DCMAKE_CXX_FLAGS=$ExtraFlags",
            "-DCMAKE_PROJECT_INCLUDE=$(Join-Path $root 'native\host\InjectHost.cmake')",
            "-DPKG_CONFIG_EXECUTABLE=$(Join-Path $HostRoot 'msys64\ucrt64\bin\pkg-config.exe')",
            '-DDARKTABLE_ENGINE_ONLY=ON', '-DUSE_OPENMP=ON', '-DUSE_OPENCL=OFF', '-DUSE_LUA=OFF', '-DUSE_MAP=OFF',
            '-DUSE_CAMERA_SUPPORT=OFF', '-DUSE_COLORD=OFF', '-DUSE_KWALLET=OFF', '-DUSE_LIBSECRET=OFF',
            '-DUSE_PORTMIDI=OFF', '-DUSE_GMIC=OFF', '-DUSE_AI=OFF', '-DUSE_SDL2=OFF', '-DUSE_ICU=OFF',
            '-DUSE_GRAPHICSMAGICK=OFF', '-DUSE_IMAGEMAGICK=OFF', '-DUSE_OPENJPEG=OFF', '-DUSE_JXL=OFF',
            '-DUSE_WEBP=OFF', '-DUSE_AVIF=OFF', '-DUSE_HEIF=OFF', '-DUSE_XCF=OFF', '-DUSE_OPENEXR=OFF',
            '-DUSE_XMLLINT=OFF', '-DBUILD_PRINT=OFF', '-DBUILD_CMSTEST=OFF', '-DBUILD_RS_IDENTIFY=OFF',
            '-DBUILD_TESTING=OFF', '-DTESTBUILD_OPENCL_PROGRAMS=OFF'
        )
        & (Join-Path $cmakeBin 'cmake.exe') -S $source -B $build @options *> ($log -replace 'build\.log$','configure.log')
        if ($LASTEXITCODE -ne 0) { throw "Configure failed; see $($log -replace 'build\.log$','configure.log')" }
    }
    $iops = @(Select-String -Path (Join-Path $source 'src\iop\CMakeLists.txt') -Pattern '^\s*add_iop\((\w+) ' |
        ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique)
    $targets = @('lib_darktable', 'png', 'jpeg', 'tiff', 'pdf', 'ppm', 'pfm', 'darkdroid_host_smoke', 'darkdroid_jni') + $iops
    & (Join-Path $cmakeBin 'ninja.exe') -C $build -k 0 @targets *> $log
    $code = $LASTEXITCODE
} finally {
    foreach ($k in $saved.Keys) {
        if ($null -eq $saved[$k]) { Remove-Item "env:$k" -ErrorAction SilentlyContinue }
        else { Set-Item "env:$k" $saved[$k] }
    }
}
$failed = @(Select-String -Path $log -Pattern '^FAILED:')
"ninja exit=$code failed=$($failed.Count)"
if ($code -ne 0) { throw "Android engine build failed; see $log" }
Write-Host "Android engine built in $build"
