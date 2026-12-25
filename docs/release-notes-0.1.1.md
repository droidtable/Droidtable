# Droidtable 0.1.1 (preview)

Second preview. The only change from 0.1.0: **Droidtable now runs on Android 14.**

- **App version:** 0.1.1 (`versionCode` 2)
- **Engine:** darktable 5.6.2, Droidtable engine package `5.6.2-dd.54` (the same darktable source as `dd.53`,
  rebuilt with its dependencies for Android 14 / API 34)
- **Requires:** Android 14 or newer, arm64 phone or tablet
- **License:** GPL-3.0-or-later. Corresponding source:
  - App: the source of tag `v0.1.1` in [droidtable/Droidtable](https://github.com/droidtable/Droidtable).
  - Engine (darktable 5.6.2 fork): [`droidtable-5.6.2-dd.54`](https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.54).
  - Third-party libraries: [`sources-0.1.0`](https://github.com/droidtable/droidtable-dependency-sources/releases/tag/sources-0.1.0)
    (unchanged; the same source archives, now compiled for API 34).

## Changes

- Minimum Android version lowered from 15 (API 35) to **14 (API 34)**. The darktable engine and all its
  libraries were rebuilt for API 34; editing behavior and output are unchanged.

## Upgrading

Install 0.1.1 over 0.1.0; it is signed with the same key and keeps your settings and folder access. The
signing certificate's SHA-256 fingerprint is
`13:2C:25:C7:51:C2:D0:D4:A4:D0:3D:9B:B0:E0:64:39:32:54:49:D9:D0:ED:C0:15:8E:77:C9:6C:3B:98:79:4C`.

## Known limits

Everything in the [0.1.0 notes](https://github.com/droidtable/Droidtable/releases/tag/v0.1.0) still applies.
Android 14 was tested on an emulator (Google APIs image with ARM translation), not on a real Android 14
phone; please report problems on the issue tracker with your phone model and Android version.
