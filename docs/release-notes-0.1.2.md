# Droidtable 0.1.2 (preview)

Third preview: Lighttable thumbnails that follow darktable (including CR3), star ratings and color labels with
filters, and a choice of what happens when memory is low.

- **App version:** 0.1.2 (`versionCode` 3)
- **Engine:** darktable 5.6.2, Droidtable engine package `5.6.2-dd.55` (the same darktable source as `dd.54`; the
  engine adapter adds reading a RAW file's own preview through exiv2)
- **Requires:** Android 14 or newer, arm64 phone or tablet
- **License:** GPL-3.0-or-later. Corresponding source:
  - App: the source of tag `v0.1.2` in [droidtable/Droidtable](https://github.com/droidtable/Droidtable).
  - Engine (darktable 5.6.2 fork): [`droidtable-5.6.2-dd.55`](https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.55).
  - Third-party libraries: [`sources-0.1.0`](https://github.com/droidtable/droidtable-dependency-sources/releases/tag/sources-0.1.0)
    (unchanged).

## Fixed

- **Lighttable thumbnails follow darktable** ([#5](https://github.com/droidtable/Droidtable/issues/5)):
  - An edited photo shows a render of its current edit; an unedited one shows the image file's own preview, decided
    by darktable's own "altered" rule.
  - A thumbnail is never stale: each stored thumbnail knows the edit it was rendered from and is rendered again when
    the sidecar changes, also when it was changed outside the app (desktop darktable, a sync client). Changes are
    picked up when you return to the app.
  - CR3 and other files that are not TIFF-based now get a thumbnail and the correct orientation (portrait photos
    stand upright), read through the engine like darktable does.

## New

- **Star ratings and color labels** ([#6](https://github.com/droidtable/Droidtable/issues/6)): long-press a photo
  in the Lighttable to reject it, give it 1 to 5 stars, or toggle darktable's five color labels. The tile shows
  the stars and color dots.
  - They are stored in the XMP sidecar exactly as darktable stores them (`xmp:Rating`, `darktable:colorlabels`),
    so desktop darktable shows them after a sync, and ratings set on the desktop show up in the app. Only those
    values change in the file; your edit history stays untouched.
  - A photo without a sidecar shows darktable's import rating: the camera's own rating if it has one, otherwise
    1 star. Rating such a photo creates its sidecar, as darktable does.
- **Rating and color filters:** the Lighttable's Filter dialog gains darktable's rating choices (all, all except
  rejected, rejected only, not rated, 1 to 5 stars and better) with the number of matching photos, and color
  label rules (tap a color to require it, again to exclude it), with "any" or "all". The filter is remembered.
- **Memory limit setting:** Settings > "Memory limit". "Refuse when memory is low" (default) keeps the previous
  behavior. "Only warn when memory is low" processes the photo anyway and shows a warning; if memory then runs
  out, Android may stop the engine and that render fails, but no file is changed.
- Reading a RAW's own preview and writing sidecars (ratings, labels, saves) no longer need the 2.5 GB of free
  memory a full render needs.

## Upgrading

Install 0.1.2 over 0.1.0 or 0.1.1; it is signed with the same key and keeps your settings and folder access. The
signing certificate's SHA-256 fingerprint is
`13:2C:25:C7:51:C2:D0:D4:A4:D0:3D:9B:B0:E0:64:39:32:54:49:D9:D0:ED:C0:15:8E:77:C9:6C:3B:98:79:4C`.

## Known limits

Everything in the [0.1.0 notes](https://github.com/droidtable/Droidtable/releases/tag/v0.1.0) still applies, plus:

- A sidecar with a color label written by another application (for example Lightroom or digiKam) cannot be saved
  after an edit. Changing the photo's color label in Droidtable removes that foreign label and makes the file
  savable again.
- After an engine failure the app can show the raw message "Only one initialization per process is supported"
  instead of restarting the engine by itself ([#4](https://github.com/droidtable/Droidtable/issues/4)); try again
  or reopen the app.