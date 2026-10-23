param(
    [string[]]$Targets = @('lib_darktable'),
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    [string]$BuildDirectory,
    [string]$Log
)

# Build engine targets with `ninja -k 0` and summarise the failures, as input
# for autoguard.py when porting a new darktable release (docs/darktable-fork.md).
$build = if ($BuildDirectory) { $BuildDirectory } else { Join-Path $HostRoot 'build-2d' }
if (-not $Log) { $Log = Join-Path $HostRoot ('evidence\engine-port-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '.log') }
$env:PATH = "$(Join-Path $HostRoot 'msys64\ucrt64\bin');$(Join-Path $HostRoot 'msys64\usr\bin');$env:PATH"
Push-Location $build
try { & ninja -k 0 @Targets *> $Log; $code = $LASTEXITCODE } finally { Pop-Location }
$failed = @(Select-String -Path $Log -Pattern '^FAILED:')
"exit=$code failed=$($failed.Count) log=$Log"
$failed | ForEach-Object { if ($_.Line -match '(\w+)\.dir/(\S+?)\.obj') { "FAILED $($Matches[1]) $($Matches[2])" } }
Select-String -Path $Log -Pattern 'fatal error:' | ForEach-Object { $_.Line -replace '^.*?/src/', '' } |
    Group-Object | Sort-Object Count -Descending | Select-Object Count, Name | Format-Table -AutoSize | Out-String -Width 250
