param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$NdkVersion = '29.0.14206865',
    [string]$CMakeVersion = '3.31.6',
    [int]$ApiLevel = 35,
    [string]$Adb = (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
    [switch]$BuildOnly
)

# Step 2e toolchain gate: cross-compile the arm64-v8a check library/executable,
# verify 16 KB ELF segment alignment, and run it on a connected device.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sdk = Join-Path $HostRoot 'android-sdk'
$ndk = Join-Path $sdk "ndk\$NdkVersion"
$cmakeBin = Join-Path $sdk "cmake\$CMakeVersion\bin"
$source = Join-Path $root 'native\toolchain-check'
$build = Join-Path $HostRoot 'build-android-check'
foreach ($path in @($ndk, (Join-Path $cmakeBin 'cmake.exe'), (Join-Path $cmakeBin 'ninja.exe'))) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Missing Android toolchain component: $path" }
}
if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
& (Join-Path $cmakeBin 'cmake.exe') -S $source -B $build -G Ninja `
    "-DCMAKE_MAKE_PROGRAM=$(Join-Path $cmakeBin 'ninja.exe')" `
    "-DCMAKE_TOOLCHAIN_FILE=$(Join-Path $ndk 'build\cmake\android.toolchain.cmake')" `
    -DANDROID_ABI=arm64-v8a "-DANDROID_PLATFORM=android-$ApiLevel" -DANDROID_STL=c++_shared `
    -DCMAKE_BUILD_TYPE=Release
if ($LASTEXITCODE -ne 0) { throw 'Configure failed' }
& (Join-Path $cmakeBin 'cmake.exe') --build $build
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }

$prebuilt = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64'
$readelf = Join-Path $prebuilt 'bin\llvm-readelf.exe'
$stl = Join-Path $prebuilt 'sysroot\usr\lib\aarch64-linux-android\libc++_shared.so'
$omp = @(Get-ChildItem (Join-Path $prebuilt 'lib\clang') -Recurse -Filter 'libomp.so' |
    Where-Object FullName -match '\\aarch64\\')
if ($omp.Count -ne 1) { throw "Expected one arm64 libomp.so in the NDK, found $($omp.Count)" }
$artifacts = @((Join-Path $build 'libdarkdroid_check.so'), (Join-Path $build 'darkdroid_check_run'), $stl, $omp[0].FullName)
$report = [ordered]@{ ndk = $NdkVersion; apiLevel = $ApiLevel; abi = 'arm64-v8a'; elf = @() }
foreach ($file in $artifacts) {
    $header = & $readelf -h $file
    $machine = ($header | Select-String 'Machine:\s+(.*)').Matches[0].Groups[1].Value.Trim()
    $loads = @(& $readelf -lW $file | Where-Object { $_ -match '^\s+LOAD\s' })
    $aligns = @($loads | ForEach-Object { [Convert]::ToInt64((($_ -split '\s+')[-1]), 16) })
    $needed = @(& $readelf -dW $file | Select-String 'NEEDED.*\[(.+)\]' | ForEach-Object { $_.Matches[0].Groups[1].Value })
    $entry = [ordered]@{ file = Split-Path -Leaf $file; machine = $machine
        minLoadAlignment = ($aligns | Measure-Object -Minimum).Minimum; needed = $needed }
    $report.elf += $entry
    if ($machine -notmatch 'AArch64') { throw "$($entry.file) is not AArch64: $machine" }
    if ($entry.minLoadAlignment -lt 16384) { throw "$($entry.file) LOAD alignment $($entry.minLoadAlignment) < 16 KB" }
}
$shipped = @($artifacts | ForEach-Object { Split-Path -Leaf $_ })
$system = @('libc.so', 'libm.so', 'libdl.so', 'liblog.so', 'libandroid.so')
foreach ($entry in $report.elf) {
    foreach ($lib in $entry.needed) {
        if ($shipped -notcontains $lib -and $system -notcontains $lib) { throw "$($entry.file) needs unshipped $lib" }
    }
}
Write-Host 'ELF checks passed: AArch64 and 16 KB LOAD alignment for all libraries, including libc++_shared and libomp'

if (-not $BuildOnly) {
    $devices = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' })
    if ($devices.Count -ne 1) { throw "Expected exactly one authorized adb device, found $($devices.Count); use -BuildOnly to skip" }
    $remote = '/data/local/tmp/darkdroid-check'
    & $Adb shell "rm -rf $remote && mkdir -p $remote" | Out-Null
    foreach ($file in $artifacts) {
        # adb reports push progress on stderr, which Windows PowerShell treats as an error record
        $ErrorActionPreference = 'Continue'
        & $Adb push $file "$remote/" 2>&1 | Out-Null
        $pushed = $LASTEXITCODE
        $ErrorActionPreference = 'Stop'
        if ($pushed -ne 0) { throw "adb push failed for $file" }
    }
    & $Adb shell "chmod 755 $remote/darkdroid_check_run" | Out-Null
    $output = & $Adb shell "cd $remote && LD_LIBRARY_PATH=$remote ./darkdroid_check_run; echo EXIT=`$?"
    $output | ForEach-Object { Write-Host "  device: $_" }
    $report.device = [ordered]@{
        model = (& $Adb shell getprop ro.product.model).Trim()
        android = (& $Adb shell getprop ro.build.version.release).Trim()
        sdk = (& $Adb shell getprop ro.build.version.sdk).Trim()
        soc = (& $Adb shell getprop ro.soc.model).Trim()
        output = $output
    }
    if (-not ($output -contains 'RESULT=PASS') -or -not ($output -contains 'EXIT=0')) { throw 'Device check failed' }
    & $Adb shell "rm -rf $remote" | Out-Null
}
$report | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $HostRoot 'evidence\android-toolchain-check.json') -Encoding UTF8
Write-Host "Android toolchain check passed$(if ($BuildOnly) { ' (build only)' })"
