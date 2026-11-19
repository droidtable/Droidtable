# SPDX-License-Identifier: CC0-1.0
# Renders every PNG in branding/png and the legacy launcher mipmaps from the
# SVG sources in branding/. Needs rsvg-convert from the user-local MSYS2.
param(
    [string]$HostRoot = 'D:\privat\Programming\droidtable-build'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$rsvg = Join-Path $HostRoot 'msys64\ucrt64\bin\rsvg-convert.exe'
if (-not (Test-Path -LiteralPath $rsvg -PathType Leaf)) {
    throw "rsvg-convert is missing; install it with: pacman -S mingw-w64-ucrt-x86_64-librsvg"
}
$brand = Join-Path $root 'branding'
$png = Join-Path $brand 'png'
$res = Join-Path $root 'app\src\main\res'
New-Item -ItemType Directory -Force $png | Out-Null

function Render([string]$svg, [string]$out, [int]$w, [int]$h = $w) {
    & $rsvg -w $w -h $h (Join-Path $brand $svg) -o $out
    if ($LASTEXITCODE -ne 0) { throw "rsvg-convert failed for $svg" }
    Write-Host "$out ($w x $h)"
}

foreach ($s in 16, 32, 48, 64, 128, 256, 512, 1024) {
    Render 'droidtable-mark.svg' (Join-Path $png "droidtable-mark-$s.png") $s
}
foreach ($s in 48, 72, 96, 144, 192, 512) {
    Render 'droidtable-icon.svg' (Join-Path $png "droidtable-icon-$s.png") $s
    Render 'droidtable-icon-round.svg' (Join-Path $png "droidtable-icon-round-$s.png") $s
}
Render 'droidtable-playstore.svg' (Join-Path $png 'droidtable-playstore-512.png') 512
foreach ($v in 'dark', 'light') {
    Render "droidtable-logo-$v.svg" (Join-Path $png "droidtable-logo-$v-440x112.png") 440 112
    Render "droidtable-logo-$v.svg" (Join-Path $png "droidtable-logo-$v-880x224.png") 880 224
}

# Legacy launcher icons (48 dp). With minSdk 35 the adaptive icon in
# mipmap-anydpi is used; these PNGs are the fallback for tools and stores.
$densities = [ordered]@{ mdpi = 48; hdpi = 72; xhdpi = 96; xxhdpi = 144; xxxhdpi = 192 }
foreach ($d in $densities.Keys) {
    $dir = Join-Path $res "mipmap-$d"
    New-Item -ItemType Directory -Force $dir | Out-Null
    Render 'droidtable-icon.svg' (Join-Path $dir 'ic_launcher.png') $densities[$d]
    Render 'droidtable-icon-round.svg' (Join-Path $dir 'ic_launcher_round.png') $densities[$d]
}
