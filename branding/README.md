# Droidtable branding

The Droidtable mark is a robot head peeking over an analog-photography
lighttable with three slides on it: "droid" (Android) plus "table"
(darktable's lighttable). It is an original design and does not reuse
darktable's logo or Google's Android robot.

## License

All files in this directory, `tools/Render-Branding.ps1`, and the launcher icon
resources (`app/src/main/res/mipmap-*/ic_launcher*`,
`app/src/main/res/drawable/ic_launcher_*.xml`,
`app/src/main/res/values/ic_launcher_background.xml`) are dedicated to the
public domain under **CC0 1.0 Universal** (`SPDX-License-Identifier: CC0-1.0`,
full text in [LICENSES/CC0-1.0.txt](../LICENSES/CC0-1.0.txt)). They contain no
third-party artwork or fonts. CC0 is compatible with the project's
GPL-3.0-or-later code.

## Palette (5 colours)

| Colour    | Use                         |
|-----------|-----------------------------|
| `#3fb950` | robot (head, antenna, hands)|
| `#0d1117` | eyes, icon background       |
| `#30363d` | lighttable frame and legs   |
| `#e6edf3` | glowing lighttable surface  |
| `#58a6ff` | slides                      |

The light wordmark uses `#1a7f37` / `#0d1117` for contrast on white.

## Files

| Source SVG                   | Use                                                   |
|------------------------------|-------------------------------------------------------|
| `droidtable-mark.svg`        | Mark on transparent background (100×100 viewBox)      |
| `droidtable-icon.svg`        | Rounded-square app icon (legacy launcher, README)     |
| `droidtable-icon-round.svg`  | Round app icon (legacy round launcher)                |
| `droidtable-playstore.svg`   | Full-bleed 512×512 store icon (store applies the mask)|
| `droidtable-logo-dark.svg`   | Mark + wordmark for dark backgrounds (`#0d1117`)      |
| `droidtable-logo-light.svg`  | Mark + wordmark for light backgrounds                 |

The wordmark is drawn with geometric stroke paths, so the SVGs need no font.
Every SVG is self-contained.

The Android launcher icon is the adaptive icon in
`app/src/main/res/mipmap-anydpi/` (background `#0d1117`, foreground and
themed-icon monochrome layer as vector drawables, mark scaled to 0.54 to stay
inside the safe zone). Because `minSdk` is 34 (adaptive icons need 26) the launcher always uses it; the
density PNGs in `mipmap-*dpi` are the legacy 48 dp fallback.

## Regenerating the PNGs

`png/` and the `mipmap-*dpi` PNGs are rendered, not drawn. After changing an
SVG run:

```powershell
.\tools\Render-Branding.ps1
```

It uses `rsvg-convert` from the user-local MSYS2 in `droidtable-build`. When
changing the mark, update the path data in `droidtable-mark.svg`, the four
other SVGs, and both `ic_launcher_*.xml` vector drawables together.

PNG sizes: mark 16–1024 px; icons 48, 72, 96, 144, 192, 512 px (square and
round); Play Store 512 px; logos 440×112 and 880×224 px; launcher mipmaps
48/72/96/144/192 px (mdpi–xxxhdpi).
