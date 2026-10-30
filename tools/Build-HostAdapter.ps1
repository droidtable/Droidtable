param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$bash = Join-Path $HostRoot 'msys64\usr\bin\bash.exe'
$hook = Join-Path $root 'native\host\InjectHost.cmake'
if (-not (Test-Path -LiteralPath $bash -PathType Leaf)) { throw 'User-local MSYS2 is missing' }
if (-not (Test-Path -LiteralPath (Join-Path $HostRoot 'build\CMakeCache.txt'))) {
    throw 'Build the pinned desktop baseline (Step 2b) first'
}
$oldRoot = $env:DARKDROID_ADAPTER_HOST_ROOT
$oldHook = $env:DARKDROID_ADAPTER_HOOK
$env:DARKDROID_ADAPTER_HOST_ROOT = [IO.Path]::GetFullPath($HostRoot)
$env:DARKDROID_ADAPTER_HOOK = $hook
$oldSystem = $env:MSYSTEM
$oldInvoking = $env:CHERE_INVOKING
try {
    $env:MSYSTEM = 'UCRT64'
    $env:CHERE_INVOKING = '1'
    @'
set -euo pipefail
cd "$(cygpath -u "$DARKDROID_ADAPTER_HOST_ROOT")"
test "$(git -C source rev-parse HEAD)" = 20891f6c6fa7be995e5bf9dff9d1ee5062051773
test -z "$(git -C source status --porcelain=v1 --untracked-files=all)"
cmake -S source -B build "-DCMAKE_PROJECT_INCLUDE=$(cygpath -m "$DARKDROID_ADAPTER_HOOK")" > evidence/adapter-configure.log 2>&1
cmake --build build --target darkdroid_host_smoke darkdroid_host_worker darkdroid_xmp_test darkdroid_host_default_probe darkdroid_host_export_probe --parallel 2 > evidence/adapter-build.log 2>&1
cp build/CMakeCache.txt evidence/adapter-CMakeCache.txt
cp build/compile_commands.json evidence/adapter-compile_commands.json
git -C source status --porcelain=v1 --untracked-files=all > evidence/adapter-source-status.txt
test ! -s evidence/adapter-source-status.txt
'@ | & $bash --login -s
    if ($LASTEXITCODE -ne 0) {
        throw "Host adapter build failed; inspect $HostRoot\evidence\adapter-configure.log and adapter-build.log"
    }
} finally {
    $env:MSYSTEM = $oldSystem
    $env:CHERE_INVOKING = $oldInvoking
    $env:DARKDROID_ADAPTER_HOST_ROOT = $oldRoot
    $env:DARKDROID_ADAPTER_HOOK = $oldHook
}
Write-Host "Host worker built: $HostRoot\build\darkdroid-host\darkdroid_host_worker.exe"
