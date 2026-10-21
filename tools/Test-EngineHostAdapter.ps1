param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    # DARKTABLE_ENGINE_ONLY=ON build tree with the injected host targets
    [string]$EngineBuildDirectory
)

# Runs the host adapter regression suite against the GTK-free engine build and
# verifies that no GTK library is loaded at runtime. Desktop darktable-cli
# remains the pixel reference.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $EngineBuildDirectory) { $EngineBuildDirectory = Join-Path $HostRoot 'build-2d' }
$EngineBuildDirectory = [IO.Path]::GetFullPath($EngineBuildDirectory)
$cache = Join-Path $EngineBuildDirectory 'CMakeCache.txt'
if (-not (Select-String -LiteralPath $cache -Pattern '^DARKTABLE_ENGINE_ONLY:BOOL=ON$' -Quiet)) {
    throw "Not an engine-only build: $EngineBuildDirectory"
}
$bin = Join-Path $EngineBuildDirectory 'bin'
$built = Join-Path $EngineBuildDirectory 'lib\darktable\plugins'
foreach ($path in @((Join-Path $bin 'libdarktable.dll'),
                    (Join-Path $EngineBuildDirectory 'darkdroid-host\darkdroid_host_smoke.exe'),
                    (Join-Path $EngineBuildDirectory 'darkdroid-host\darkdroid_host_worker.exe'))) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Missing engine artifact: $path" }
}

# Stage exactly the plugins built in engine mode, in the installed lib\darktable layout.
$stage = Join-Path $HostRoot 'engine-stage\lib\darktable'
if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
$plugins = @(Get-ChildItem -LiteralPath $built -Recurse -Filter '*.dll')
if (-not $plugins.Count) { throw "No engine plugins found under $built" }
foreach ($plugin in $plugins) {
    $relative = $plugin.FullName.Substring($built.Length + 1)
    $target = Join-Path (Join-Path $stage 'plugins') $relative
    [void](New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force)
    Copy-Item -LiteralPath $plugin.FullName -Destination $target
}
Write-Host "Staged $($plugins.Count) engine plugins in $stage"

$run = & (Join-Path $PSScriptRoot 'Test-HostAdapter.ps1') -HostRoot $HostRoot `
    -BuildDirectory $EngineBuildDirectory -ModuleDirectory $stage -RuntimeBinDirectory $bin
$run = @($run)[-1]

# One extra preview render while sampling the process's loaded modules.
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$fixture = @($inventory.cases | Where-Object id -eq 'canon-cr2-sample1')[0]
$local = Join-Path $root 'compatibility\local'
$work = Join-Path $run 'runtime-library-check'
[void](New-Item -ItemType Directory -Path $work)
$oldPath = $env:PATH
$loaded = @{}
try {
    $env:PATH = "$bin;$(Join-Path $HostRoot 'msys64\ucrt64\bin');$env:SystemRoot\System32;$env:SystemRoot"
    $arguments = @((Join-Path $HostRoot 'install\share\darktable'), $stage, $work,
        (Join-Path $local $fixture.rawPath), (Join-Path $local $fixture.xmpPath),
        '2048', '1', '0', '0', '0', 'none') | ForEach-Object { '"' + $_ + '"' }
    $process = Start-Process -FilePath (Join-Path $EngineBuildDirectory 'darkdroid-host\darkdroid_host_smoke.exe') `
        -ArgumentList $arguments -PassThru -NoNewWindow `
        -RedirectStandardOutput (Join-Path $work 'stdout.txt') -RedirectStandardError (Join-Path $work 'stderr.txt')
    [void]$process.Handle
    while (-not $process.HasExited) {
        try {
            (Get-Process -Id $process.Id -ErrorAction Stop).Modules |
                ForEach-Object { $loaded[$_.ModuleName.ToLowerInvariant()] = $_.FileName }
        } catch { }
        Start-Sleep -Milliseconds 200
    }
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw "Runtime library check render exited $($process.ExitCode); see $work" }
} finally { $env:PATH = $oldPath }
$loaded.GetEnumerator() | Sort-Object Key | ForEach-Object { "$($_.Key)`t$($_.Value)" } |
    Set-Content (Join-Path $work 'loaded-modules.txt') -Encoding UTF8
$gtk = @($loaded.Keys | Where-Object { $_ -match '^lib(gtk|gdk)-3|^libatk|^libepoxy' })
if ($gtk.Count) { throw "GTK libraries were loaded by the engine: $($gtk -join ', ')" }
$core = $loaded['libdarktable.dll']
if (-not $core -or -not $core.StartsWith($bin, [StringComparison]::OrdinalIgnoreCase)) {
    throw "libdarktable.dll was not loaded from the engine build: $core"
}
Get-ChildItem -LiteralPath $work -Filter '*.png' | Remove-Item
[ordered]@{
    engineBuildDirectory = $EngineBuildDirectory
    stagedPlugins = @($plugins | ForEach-Object { $_.FullName.Substring($built.Length + 1) })
    loadedModuleCount = $loaded.Count
    gtkLibrariesLoaded = @()
    libdarktable = $core
} | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $run 'engine-result.json') -Encoding UTF8
Write-Host "Engine host adapter checks passed: $run"
$run
