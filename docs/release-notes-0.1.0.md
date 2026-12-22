# Droidtable 0.1.0 (preview)

First public preview. Droidtable is an Android photo editor that runs darktable's own processing
engine and reads and writes the same XMP sidecar files as desktop darktable.

- **App version:** 0.1.0 (`versionCode` 1)
- **Engine:** darktable 5.6.2, Droidtable engine package `5.6.2-dd.53`
- **Requires:** Android 15 or newer, arm64 phone or tablet
- **License:** GPL-3.0-or-later. Corresponding source:
  - App: the source of tag `v0.1.0` in [droidtable/Droidtable](https://github.com/droidtable/Droidtable).
  - Engine (darktable 5.6.2 fork): [`droidtable-5.6.2-dd.53`](https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.53).
  - Third-party libraries: [`sources-0.1.0`](https://github.com/droidtable/droidtable-dependency-sources/releases/tag/sources-0.1.0).

## What it does

- Browse a photo folder you grant access to (RAW, JPEG and other common formats), with thumbnails.
- Edit in a Darkroom with darktable's modules, 35 of them as touch cards: exposure, white balance, color
  calibration, color balance rgb, crop, rotate and flip, rotate and perspective, lens correction, vignette,
  highlight reconstruction, tone equalizer, sigmoid, AgX, filmic rgb, rgb primaries, color equalizer, color
  harmonizer, local contrast, sharpen, contrast equalizer, diffuse or sharpen, denoise (profiled), astrophoto
  denoise, haze removal, hot pixels, raw chromatic aberrations, chromatic aberrations, grain, censorize, blurs,
  enlarge canvas, framing, retouch, graduated density and external raster masks.
- Drawn and parametric masks on every module that supports blending.
- History, undo and redo, snapshots, zoom up to 1600 %, duplicate versions of a photo.
- Export to JPEG, PNG, TIFF, PDF, PPM and PFM.
- A display check (backlight and a warning when Night Light or color correction is on).
- Edits are saved to the same `.xmp` sidecar desktop darktable uses, so a photo can move between phone and desktop.
  The same engine code renders the image, with results matching desktop within the measured tolerance.

## Compatibility

- Sidecars are compatible with **darktable 5.6.2**. 5.6.1 is assumed to work but has not been tested.
- Sidecars written by a newer darktable than the engine are refused instead of being misread.
- Tested with three Canon CR2 photos plus a few JPEG and TIFF samples. Other cameras (including X-Trans
  and CR3) and older sidecar versions are not covered yet. Please report what you find.
- Only scene-referred workflows are supported (sigmoid, filmic, AgX).

## Known limits

- **"Open with" from a file manager is not ready.** Open photos from the Droidtable library instead.
- **CR3 and other non-TIFF RAW containers** have no thumbnails and no EXIF orientation; the rotate and flip
  buttons are disabled while the orientation is Auto.
- **Photo folders:** the Android file picker on some phones (checked on the Fairphone 6) refuses to grant the
  Download folder or the storage root. A single file opened through "Open with" cannot reach its sidecar.
  Use a normal folder such as Pictures or a subfolder.
- **Color shift warning:** it detects Night Light, color correction and color inversion, but not grayscale or
  Bedtime mode, which apps cannot read. Switch such modes off while editing.
- **Speed and memory:** a full-size render uses 1.5 to 2.4 GiB of RAM and takes 20 to 45 seconds on the
  Fairphone 6 (8 cores) while the app is on screen; the first preview of a large RAW can take longer. Renders
  and exports run slower, up to six times, when the app is in the background or the screen is off. On a phone
  with little free memory the app refuses the photo with a "Not enough free memory" message (it needs about
  2.7 GB free, counting what the engine already holds); close other apps and try again.
- Only a few modules are editable as cards. Other darktable modules in a sidecar are kept and rendered, and
  shown as a name-only header, but cannot be changed.
- No library features such as ratings, labels, tags or batch export yet. English only.
- Tested on one device (Fairphone 6, 12 GB RAM, Android 17). Tablets and other manufacturers' phones are not verified.
- The app has no network access and sends nothing anywhere. It writes only the sidecars and the exports you start.

## Install

1. Download the APK from the release page.
2. Allow your browser or file manager to install apps from unknown sources.
3. Open the APK and install it. Check the signing certificate if you like: its SHA-256 fingerprint is
   `13:2C:25:C7:51:C2:D0:D4:A4:D0:3D:9B:B0:E0:64:39:32:54:49:D9:D0:ED:C0:15:8E:77:C9:6C:3B:98:79:4C`.
4. Updates must be installed over the old version; they keep your settings.

## Feedback

Please report problems and unsupported cameras on the issue tracker of the project's GitHub repository, and
include the phone model, the Android version, the camera and the step that failed. For a crash or a failed
render, open Settings > Share diagnostics and attach the file: it holds the versions, the free memory and the
recent failures, with photo names and paths removed. Check it before you send it; nothing leaves the phone unless
you share it.
