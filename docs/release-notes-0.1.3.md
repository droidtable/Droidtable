# Droidtable 0.1.3 (preview)

Fourth preview: the **bloom** module, **copy/paste of an edit between two photos**, and the always-on RAW modules
(raw black/white point, demosaic, input and output color profile) as full module cards. All phone-verified on the
Fairphone 6.

- **App version:** 0.1.3 (`versionCode` 4)
- **Engine:** darktable 5.6.2, Droidtable engine package `5.6.2-dd.57` (the same darktable source as `dd.55`; the
  engine adapter adds the bloom module and history paste support)
- **Requires:** Android 14 or newer, arm64 phone
- **License:** GPL-3.0-or-later. Corresponding source:
  - App: the source of tag `v0.1.3` in [droidtable/Droidtable](https://github.com/droidtable/Droidtable).
  - Engine (darktable 5.6.2 fork): [`droidtable-5.6.2-dd.57`](https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.57).
  - Third-party libraries: [`sources-0.1.0`](https://github.com/droidtable/droidtable-dependency-sources/releases/tag/sources-0.1.0)
    (unchanged).

## New

- **Bloom module card:** darktable's bloom (glow) with its three sliders (size, threshold, strength), using the
  same scroller controls as every other slider (drag to change, tap the value to type, double-tap to reset).
  Edits save to the XMP sidecar exactly like darktable, and desktop darktable renders them (verified both ways:
  the phone-written sidecar renders in desktop darktable 5.6.2, pixel-identical desktop reload in the host
  proof).
- **Copy and paste an edit between two photos** ([#7](https://github.com/droidtable/Droidtable/issues/7), one photo
  to one photo): long-press a photo in the Lighttable and choose "Copy edit", then long-press another photo and
  "Paste edit". You choose **Overwrite** (replace the target's history) or **Append** (merge; the source's last
  instance per module wins). The paste is validated and written through the safe sidecar path, and desktop
  darktable renders an overwrite paste pixel-identically to the source. Limits: one target photo at a time, and
  a photo that is currently open in the Darkroom cannot be copied from (close it first).
- **Always-on RAW module cards:** every RAW import starts with raw black/white point, demosaic, input color
  profile and output color profile active; they now appear as normal cards under "active modules" (no power
  switch, exactly like desktop; gamma stays hidden, also like desktop):
  - *Raw black/white point:* four black-level sliders and the white point, as scrollers.
  - *Demosaic:* the method list matches the sensor (Bayer lists PPG, AMaZE, VNG4, RCD, LMMSE and dual variants;
    no X-Trans entries), plus the capture-sharpen section with its radius slider.
  - *Input/output color profile:* the image-specific input profiles first (this build lists the standard color
    matrix for the tested Canon cameras), then the built-ins; working profile and gamut clipping; the output
    card's "Export profile" is what exports use (the export dialog itself has no profile picker).
- **RGB curve and RGB levels module cards** (like desktop darktable): graphs and color pickers, per-channel
  curves and levels. Like desktop's default scene-referred group they are not part of the base group, so add
  them from the module search or another group.
- **Scroller slider style (new default):** every module-card slider is a wheel "scroller": the value stays at the
  center marker, the tick scale scrolls under it, dragging reaches the whole range, it snaps to the field's step,
  tapping the value lets you type a number, and a double-tap resets to the default. Settings > "Slider style"
  switches all of them back to the plain slider. Modules with their own graphs (AgX, filmic rgb, the equalizers,
  color harmonizer) keep them; the astrophoto denoise "patch size" stays a plain slider because its integer
  range does not scroll well.
- **Module search in the Darkroom:** a magnifier button at the end of the module-group icon row opens a search
  field (keyboard shown); matching modules (by title or operation name, case-insensitive, alphabetical) appear
  as ordinary cards below it. Switching a result on puts it into the "active modules" group; picking a group
  closes the search again.

## Upgrading

Install 0.1.3 over 0.1.0 to 0.1.2; it is signed with the same key and keeps your settings and folder access. The
signing certificate's SHA-256 fingerprint is
`13:2C:25:C7:51:C2:D0:D4:A4:D0:3D:9B:B0:E0:64:39:32:54:49:D9:D0:ED:C0:15:8E:77:C9:6C:3B:98:79:4C`.

## Known limits

Everything in the [0.1.2 notes](https://github.com/droidtable/Droidtable/releases/tag/v0.1.2) still applies
(including the foreign `xmp:Label` save limit and [#4](https://github.com/droidtable/Droidtable/issues/4)), plus:

- Paste of an edit works on **one photo at a time**; there is no multi-select paste yet.
- Tested on one phone model (Fairphone 6, Android 17, 12 GB RAM) and three Canon CR2 fixtures plus a few
  non-RAW samples. Other manufacturers' phones and a real Android 14 device are not yet verified; tablets are
  out of scope for the 0.1.x previews (owner decision 2026-12-31). Please report problems on the issue tracker
  with your phone model and Android version.
- The Android 14 build was only run on an emulator up to the Lighttable (the engine needs a real arm64 device).
