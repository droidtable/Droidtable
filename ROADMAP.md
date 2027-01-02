# Droidtable roadmap

This file is the entry point for resuming work in a later chat. It holds the plan, the current status, the
decisions that still bind, and the open work. Finished work is kept as a short summary; its evidence lives in
`docs/` (`native-engine.md`, `test-coverage.md`, `compatibility.md`, `native/host/README.md`). The previous,
fully detailed version of this file (per-step evidence, phone-check logs, design notes of finished items) is in
git history at commit `3096137`.

## Goal and architecture

Build a touch-friendly Android version of darktable that reuses actual darktable
processing code and interoperates with desktop sidecars. Do not build a separate
Kotlin implementation of darktable's processing mathematics or XMP parameters.

The intended architecture is:

```text
Kotlin UI (main app process)
        |
Android IPC (bound engine service in :engine process)
        |
JNI + Droidtable-owned native worker
        |
Pinned darktable core and processing modules
```

Do not load darktable into the UI process: the host audit found upstream fatal
exits and process-global signal changes. The engine runs in the `:engine` process; the UI
survives and reports engine death.

Darktable is primarily C with C++ components. Its CLI can render without a display,
but the upstream build still depends on desktop infrastructure, including GTK.
The Android engine is a GTK-free port kept in the public fork `droidtable/darktable`.

Droidtable has no library database: the engine runs on an in-memory library per request, so the folder listing, the
thumbnail cache and any metadata (ratings, labels, tags — read from and written to the XMP sidecar to stay
desktop-compatible, see F3) live in the app.

Use `droidtable` as the root Kotlin package and Android namespace, with subpackages
such as `droidtable.ui`, `droidtable.engine`, `droidtable.storage`, and
`droidtable.library`. The application ID is `droidtable.app` (a single segment is invalid); changing it
changes the installed app's identity. Do not retain `com.michaeljakubec` in the
eventual app package.

## Status and next action

**Current step: 5** (editor, in progress) with the first public preview as the next milestone (see "First public
preview" below). Steps 1a-1c, 2, 3 and 4 are complete; 1d is partly open. Updated 2026-12-19.
Pre-releases published: 0.1.0 (2026-12-22), 0.1.1 (2026-12-25, Android 14), 0.1.2 (2026-12-28, issues #5 and #6, memory
limit setting; evidence in `docs/release.md`). Open issues: #3 (beta testing offer), #4 (automatic engine recovery), #17 (F-Droid channel: metadata, signing, engine build-from-source).
In a new session also read `docs/development.md` (workspace, commands, machine pitfalls).

| Step | State | Details |
| --- | --- | --- |
| 1a-1c Desktop target, contract, references | Complete for darktable 5.6.2 | `docs/compatibility.md` |
| 1d Baseline expansion | Partly: masks, instances, custom order, ARM tolerances done; X-Trans/LibRaw, legacy migration, 5.6.1 and a broad corpus open | `docs/compatibility.md`, `docs/test-coverage.md` |
| 2a-2d Source audit, desktop build, host worker, GTK-free engine (all 93 modules) | Complete, bit-exact with desktop | `docs/native-engine.md`, `native/host/README.md` |
| 2e-2f Android NDK toolchain, engine on Android | Complete; all fixtures render on the Fairphone 6 within tolerance | `docs/native-engine.md` |
| 2g Fork and engine packages | Complete; fork `droidtable/darktable`, engine tags `droidtable-5.6.2-dd.N` published as pre-releases (current pin: see `compatibility/darktable-target.json`; highest tag mentioned here is dd.53) | `docs/darktable-fork.md` |
| 2h-2i Engine in the APK, `:engine` process, Binder contract, on-device validation | Complete (2026-10-24) | `docs/native-engine.md` |
| 3 Kotlin Android shell | Complete (2026-10-24) | this file |
| 4 Sidecar round-tripping | Complete (2026-10-26): host proof, safe save, Binder/SAF wiring, phone-verified edit, save, reload and failure injection | this file |
| 5 Small editor | In progress: Lighttable, Darkroom, 35 editable module cards (`EDITABLE_OPERATIONS`), masks M0-M4, history/undo/compress, snapshots, zoom, export, settings. Remaining: see "Step 5" | this file, `Roadmap_mask.md` |
| 6 Optimize and maintain | Mostly open; incremental preview and zoomed view done | this file |

## First public preview

New section (2026-12-19), consolidating what stands between the current state and a first public release. It
links to the places where each item is tracked; items marked **new** were not tracked anywhere before.

### Proposed preview scope (owner to confirm)

A **preview** release is an editor for darktable RAW (and common image) files on Android 14+ arm64 devices,
reading and writing darktable-compatible XMP sidecars, scene-referred workflows only, with the known limits listed
in its release notes. It is not a full Lightroom-style library manager and does not claim broad camera
compatibility yet (see E). Proposed **exit gate**: all "must" items below done, the 16 phone suites and the JVM
tests green on the release build, the owner's phone check passed, and the compliance checklist in
`docs/release.md` completed.

### A. Release engineering (must)

- [x] **A1 Release build type and signing** (2026-12-21): `release` buildType in `app/build.gradle` signs with the key
  in `D:\privat\Programming\droidtable-build\keys` (outside the repo, README there; override the properties path with
  `-Pdroidtable.keystoreProperties=`). R8/resource shrinking stay off for the first previews (open source, engine
  libraries dominate the 35 MB APK; revisit with a measured gain). `.\gradlew.bat assembleRelease` gives a signed APK
  with the expected key fingerprint (`apksigner verify`) and 16 KB aligned native libs (`zipalign -c -P 16`). Not yet
  run on the phone (a release APK has a different signature than the debug install; install it after uninstalling).
  The owner must back up the key (README in the keys folder). `docs/release.md` item 1.1.
- [x] **A2 Channel decision (owner, 2026-12-21)**: first a signed APK as a GitHub release, linked from the project
  website; Google Play (AAB, 200 MB base limit, Play App Signing) in a later preview. Rule until then: do nothing that
  blocks Play. Keep the package name and the one release signing key (it can later be registered as the Play app
  signing key, so sideloaded installs update in place), keep `versionCode` strictly increasing, keep native libs 16 KB
  page aligned, and keep the build able to produce an AAB. `docs/release.md` item 0.
- [x] **A3 Version bump**: 0.1.0 -> 0.1.1 -> 0.1.2 -> **0.1.3** (`versionCode` 4, tag `v0.1.3` = `e842831`, released
  2026-12-31, notes `docs/release-notes-0.1.3.md`; scheme: 0.MINOR.PATCH, `versionCode` +1 per release, tag `vX.Y.Z`).
  `docs/release.md` 1.2.
- [x] **A4 GPL compliance** (done 2026-12-23): dependency sources mirrored (`droidtable-dependency-sources` release `sources-0.1.0`), tag `v0.1.0`, built from the tag, license payload verified in the APK, source offer published in the pre-release notes; review 5.1-5.4 in `docs/release.md` passed (evidence `droidtable-build\evidence\release-0.1.0-review`). Open follow-up: name the mirror in `SOURCES.md` at the next engine package.
- [x] **A5 Test gate**: JVM tests green per release (0.1.3: 1311 tests, 0 failures, 22 skipped on tag `v0.1.3`); the
  phone suites on the Fairphone 6 against the debug build of the same code (0.1.3: 19 suites, all green, incl.
  `Test-AndroidRawModules.ps1` 29/29; engine dd.57 published). Release APK for 0.1.3 built from the tag worktree,
  signed (0.1.0 key), `zipalign -c -P 16 4` OK, published as pre-release v0.1.3 (2026-12-31). Release-APK on-device
  smoke test skipped: phone detached at release time. Owner phone check: passed for 0.1.0/0.1.2 features; rows 11
  and 16 in `docs/manual-checks.md` remain open by owner decision.

### B. Stability and performance (must unless noted)

- [x] **B1 Memory** (done 2026-12-22): peak engine memory is 1.5-2.4 GiB per render (docs/native-engine.md, step 2i).
  `MemoryGuard` (unit-tested) runs in `EngineClient.submit` before every engine request: it refuses with outcome
  `low-memory` and the message "Not enough free memory ... close other apps" when available memory minus the system's
  low threshold plus the engine's own resident memory is below 2.7 GB (highest measured peak plus about 6 percent).
  Decision: refuse first, no degraded mode yet. Measured only on the Fairphone 6 (12 GB); the minimum-RAM figure
  for other phones is the guard itself, not a tested device list. Untested: an actual refusal on a device (no way to
  force low memory safely); the logic is covered by JVM tests only.
  **Changed 2026-12-28 (owner):** Settings > "Memory limit" switches between "Refuse when memory is low" (default) and
  "Only warn when memory is low" (`MemoryLimit.SOFT`: the request runs, a long toast warns once per low-memory
  episode, logged as `memory-warning`; if the system then kills the engine, the request fails with the system's exit
  reason and no file is changed). Requests that never run the pixel pipeline skip the guard in both modes: the
  embedded preview and all sidecar writes (default sidecar of IMG_8136, the largest render peak, measured at
  0.29 GiB VmHWM on the Fairphone 6). Not tested on a device: a real low-memory warning or kill.
- [ ] **B2 Latency**: with the app in the foreground the app path equals the shell tool (sample1 full 25 s, preview 7 s,
  re-measured 2026-12-19; the old "1.5-4x gap" was the locked screen). Open: renders and exports are up to 6x slower
  when the app is in the background or the screen is off (see Step 6, background robustness item), and the first
  preview of a large RAW still takes 7-50 s. State expected times in the release notes. Step 6.
- [ ] **B3 Lifecycle stress**: repeated open/render/close cycles, backgrounding, rotation during render, low-memory
  kills during a save. Step 6.
- [x] **B4 Crash and diagnostics export** (done 2026-12-22, owner check passed on the phone): Settings > "Share diagnostics" builds
  a text file (versions, free memory, recent log) and opens the share sheet through a FileProvider (no permission,
  no upload). `DiagnosticsLog` keeps a rolling 2 x 256 KB log in the app's private files: failed engine requests
  (kind, outcome, stage, message; includes low-memory refusals and engine deaths with the system's exit reason),
  and UI-process crashes. Only the UI process writes. `Redaction` replaces paths, URIs and photo or sidecar names.
  Decisions: on by default, no paths or file names, successful requests are not logged. Tested on the JVM:
  `DiagnosticsTest`; the share sheet and the Application hook are Android code, covered by the manual check.
- [ ] **B5 Thermal and battery behavior** on long renders (should). Step 6.

### C. Device coverage (must)

- [x] **C1 Tablet/large-screen layout** and a real-folder run on a tablet: **out of scope for 0.1.x**
  (owner decision 2026-12-31). Earlier owner decision 2026-12-21 stands for whenever tablets return:
  no side-by-side Lighttable/Darkroom on tablets; the two stay separate screens at every size (removed from
  `DarkroomScreens.kt`). Wide windows only widen the Darkroom's own panels.
- [x] **C2 A second device**: dropped (owner decision 2027-01-02: not a blocker; the beta testers report device-specific bugs as issues). Originally: a second device besides the Fairphone 6, or at least an arm64 emulator, including a non-AOSP vendor
  skin (SAF, MediaStore "Open with" and display-filter behavior differ per OEM) (**new** as a plan).
- [ ] **C3 Platform limits to document** (found 2026-11-21/25): DocumentsUI on the Fairphone 6 refuses to grant the
  Download folder and the storage root; a file-only "Open with" grant never covers the sibling XMP, so photos in
  Downloads open without their sidecar; a persisted grant on tree X does not cover `tree/X/sub`.
- [ ] **C4 Android 14+ only** (minSdk 34, arm64-v8a only; lowered from 35 on owner request 2026-12-25 for 0.1.1,
  engine and dependencies rebuilt for API 34 as `dd.54`). Android 14 is verified on an emulator only up to the
  Lighttable: x86_64 emulators cannot run the engine (libomp aborts under ARM translation on every API level, see
  `docs/native-engine.md` "Minimum Android 14"), so a real Android 14 arm64 device is still needed. Confirm this is
  acceptable for the preview audience before announcing.

### D. Editor gaps

- [x] **D1 Unsaved Darkroom edits** (done: leaving the Darkroom by back or "Open with" asks Save, Discard or Cancel, so an export never misses pending edits; `LeaveGuard`, unit-tested; the Compose dialog is untested, manual check in `docs/manual-checks.md`).
  Also warn when leaving the Darkroom (back/close) with unsaved edits — `closePhoto()` currently discards them silently.
- [x] **D2 CR3 and other non-TIFF containers** have no thumbnails and no EXIF orientation (rotate/flip disabled while
  Auto). Canon CR3 is common, so read the CR3 container or say so in the release notes (must for the notes, should
  for the fix). **Fix implemented 2026-12-27 (issue #5, engine dd.55, protocol 22):** files the app's own parser cannot
  read get their preview and orientation from the engine's exiv2 (`dd_host_embedded_preview`, darktable's
  `dt_exif_get_thumbnail`); Windows proof on two CC0 Canon EOS R6 CR3s; phone check passed 2026-12-27 (all three CR3s, including the portrait EOS R10 sample with orientation 8,
  show their previews). Owner decision 2026-12-27: no RAW render for small embedded previews and no "use raw file
  instead of embedded JPEG" preference on a phone (issue #5, item 4 dropped).
- [x] **D3 Open owner/agent phone checks** (closed 2027-01-02): every check in `docs/manual-checks.md` has a result; the last ones (leaving with unsaved edits, share diagnostics) passed 2027-01-02. "Open with" stays not ready and is tracked as issue #19; the second-device check was dropped (see C2).
- [x] **D4 Perspective/rotate open differences to desktop** (closed 2027-01-02): see "Step 5, rotate and perspective". Lens defaults,
  saved lines and the linear auto-structure buffer are fixed (2027-01-01, dd.58 published; owner phone check passed 2027-01-02); the remaining differences are accepted by the owner, the "original format" crop drag is issue #20.
- [ ] **D5 Modules the app cannot edit yet** are shown as red name-only headers (a development aid). Decide whether
  that list stays visible in the preview and which modules are still wanted ("every module can be added",
  owner decision 2026-10-29; the scene-referred scope applies, see Decisions).
- [ ] **D6 Masks**: M5/M6 close-out and the out-of-scope list in `Roadmap_mask.md` (raster masks reused from another
  module, clone/retouch source editing, AI masks).
- [ ] **D7 Sharpen and local contrast verified against desktop on the device.**

### E. Compatibility claims (Step 1d)

- [ ] **E1** Bayer/X-Trans/LibRaw coverage, legacy parameter migration (older module versions), 5.6.1 validation and
  a multi-source RAW corpus are open. The preview should state: tested on three Canon CR2 fixtures plus a few
  non-RAW samples, darktable 5.6.2 engine, 5.6.1 assumed. Ask preview testers for more cameras (**new**).

### F. Features and polish that were not tracked (**new**; proposals for the owner to rank)

Each is a candidate for the preview ("should") or for later. None changes behavior until the owner decides.

- [ ] **F1 Onboarding and permissions**: a first-run screen explaining the photo-folder grant, that the sidecar
  is created on first save, and what the Download-folder limit means (should).
- [ ] **F2 Export options audit**: formats and settings exist (JPEG, PNG, TIFF, PDF, PPM, PFM; size, profile,
  intent, conflict handling) but there is no share-sheet/"share exported file", no batch export of a selection and
  no export progress/cancel tracked (should: share intent; later: batch).
- [ ] **F3 Library features beyond browsing**: ratings, color labels, tags, sort and filter by them (stored in the
  XMP to stay desktop-compatible), multi-select, EXIF info display (later; ratings/labels are the likely first).
- [ ] **F4 Presets and styles**: only per-module presets (atrous, diffuse, rgb curve) exist. User presets and styles
  are not tracked (later); one-photo-to-one-photo copy/paste of history landed 2026-12-30 (see Open work), multi-image
  paste is still open.
- [ ] **F5 Privacy and data note**: the app is offline and writes only the sidecars and exports; state it in the
  About screen and the store text (must if on Play, should otherwise).
- [ ] **F6 Localization and accessibility**: UI is English only; no TalkBack/large-text pass (later; the owner's
  phone runs German).
- [ ] **F7 Store listing and media**: screenshots, description, icon variants, issue tracker link (before the
  announcement).
- [ ] **F8 Offline help or link** to the docs for gestures (long-press, pinch, double-tap 100 %) (should).
- [ ] **F9 Upgrade path**: sidecar and settings compatibility between preview versions; engine package version
  shown in About (done), a note on how a newer engine package affects existing sidecars (should).

### Suggested order

1. Decide scope and channel (A2, the confirmation above).
2. Release build and signing, version bump (A1, A3) so a signed APK exists early.
3. Memory guard, diagnostics export (B1, B4; D1 done).
4. Second-device pass, close the open owner checks (C2, D3).
5. F1/F2/F8 polish, release notes with limits (D2, E1, C3).
6. Compliance checklist, tag, build from tag, publish (A4, A5).

## Decisions that still bind

Project and engine:

- **Target:** desktop scope darktable 5.6.1 or later; the engine is pinned to 5.6.2 for reproducibility. 5.6.1
  compatibility is assumed at the user's request, not tested. Later releases need explicit validation and baseline
  regeneration; the version range is no promise for unknown future histories.
- **Keep darktable's processing behavior unchanged.** Engine changes are guards, opaque types or exact headless
  equivalents, never fake GTK APIs; verify with pixel comparisons. Pristine `droidtable-build\source` stays unmodified;
  all engine changes live in the fork branch `droidtable/5.6.2-engine` (process in `docs/darktable-fork.md`).
- **License:** project source is GPL-3.0-or-later (`COPYING`; the former Apache-2.0 text is in `LICENSES`); approved
  2026-10-19. Packages are published as pre-releases on the fork tag with license texts, `SOURCES.md` and a source
  archive. The engine target is proposed upstream in stages after one upstream release adoption.
- **Platform:** `arm64-v8a` only, minSdk 34 (Android 14; 35 until 0.1.0, lowered on owner request 2026-12-25), NDK r29, c++_shared and one shared `libomp.so`, 16 KB
  aligned. Package `droidtable`, application ID `droidtable.app`. Groovy Gradle scripts stay.
- **Numerical policy:** the Android/desktop tolerance in `compatibility/comparison-policy.json` (mean and RMSE at
  most 64, at most 0.01 % of samples off by more than one 8-bit level, 0.001 % by more than four); bitwise equality
  across architectures and thread counts is not expected (libm 1-ulp differences, denoiseprofile thread dependence).
  Desktop itself is not bit-repeatable under multithreading (renders differ by up to 1/65535 on 0.5 % of samples);
  thread-dependent fixtures are compared single-threaded on both sides (`desktopRepeatability` in the policy file).
- **Private fixtures** (RAW and XMP under `docs/`, `compatibility/local/`) are never committed.
- **Unsupported histories are rejected explicitly** (native 5.6.2 would still export them).
- **Kotlin testing rule:** every piece of Kotlin app code needs a JVM unit test in the same change
  (`.\gradlew.bat testDebugUnitTest`); logic that cannot run on the JVM (Compose UI, Binder, SAF) lives in a testable
  class. Every darktable-C port is golden-tested against the C compiled verbatim.

Sidecars and saving:

- **Replayable edit list in the UI process** (`EditSession`): the engine keeps no history between requests, so an
  engine death loses nothing. The session rebases onto the published bytes only after a verified save.
- **Safe save**: stage -> in-app validator (Kotlin port of the Python oracle; only approved appended items) ->
  conflict recheck (size, mtime, SHA-256) -> backup beside the sidecar `<name>.xmp.droidtable-bak-<UTC>` (app-private
  fallback) -> truncating overwrite -> read-back verification -> drop backup; restore on failure. No atomic-replace
  assumption. No companion files beyond the `.xmp`. Automatic sidecar writing stays disabled in the engine.
- **The sidecar is never picked by hand.** Opening a RAW opens `<raw file name>.xmp` from the same folder; the app
  asks once for the photo folder (SAF tree grant, persisted, remembered across restarts). No sidecar: the RAW opens
  with darktable's defaults and the first sidecar is created on the first save (proven on host and phone).
  Duplicates are `<name>_NN.<ext>.xmp` like darktable ("Duplicate image" copies the current sidecar, "Duplicate
  original" writes the default one).
- **The engine stages the RAW under its real display name** (`rawName`); `DerivedFrom` is the one value expected to
  follow it.

Product:

- **Views like darktable:** Lighttable (browse, filter, duplicate, export) and Darkroom (develop). **Smartphone first**
  with wider Darkroom panels on large screens (window size classes, not device checks), but never the Lighttable beside
  the Darkroom (owner, 2026-12-21); portrait and landscape both supported.
  In portrait the controls area never exceeds 50 % of the screen height.
- **Scene-referred workflows only** (owner, 2026-12-06): no touch panels for the display-referred-only modules
  (`basecurve`, `shadhi`, `colorcorrection`, `colorzones`, `monochrome`, `velvia`,
  `colorize`, `splittoning`). Existing display-referred histories still render. Follow-up to implement: remove
  "display-referred (legacy)" from the Settings workflow list (`EngineProtocol.WORKFLOWS`) and the project page.
  RGB curve and RGB levels are implemented (2026-12-29), but like desktop's default scene-referred group preset
  (which has no tone/grading group, and the modules only carry IOP_GROUP_TONE|GRADING) they appear in scene-referred
  only under "active modules" when switched on; the display-referred preset lists them in "base".
  Phone check passed 2026-12-30 (Fairphone 6, `tools/Test-AndroidScroller.ps1`): scene-referred "base" lists
  Exposure but not the two cards; display-referred "base" lists them and their cards draw their graphs.
- **Workflow setting uses darktable's own preference** (`plugins/darkroom/workflow`: sigmoid, filmic, AgX, none), not a
  separate module-order choice, because order and auto-applied modules are coupled in darktable. An open photo keeps
  the workflow it was opened with.
- **Every darktable module can be added and switched on, like on the desktop** (owner, 2026-10-29): defaults, version
  and blend come from the engine; custom module orders get the new module inserted where darktable's order puts it.
- **Module UI follows desktop**: sliders and units as in `gui_init`, desktop's cascades ported and golden-tested,
  collapsible cards (collapsed by default), module groups like desktop's presets with active-modules group, cards in
  the photo's pipeline order with the last module on top, numeric entry by tapping a slider value over the hard range.
  Multi-field UI actions use one batched edit call (every edit rebuilds all panels). Every module-card slider uses
  a Saulala-style wheel "scroller" (2026-12-29; the primaries' color tracks ride on the scroller's edge) — the value stays at the center
  marker, the tick scale scrolls under it, the visible strip shows a third of the range and dragging reaches the
  rest; snaps to the field's step, double-tap resets, edits still commit on release (`SCROLLER_EXCLUDED_FIELD_IDS`,
  `ScrollerTest`). Settings > "Slider style" (`SliderStyle`, default Scroller) switches all of them between
  the plain slider and the scroller. Modules with custom cards (AgX, filmic rgb, contrast/color equalizer, color
  harmonizer, tone equalizer) keep their bauhaus sliders and graphs.
  A magnifier button at the end of the group-icon row opens a module search: an auto-focused text field
  (keyboard shown) below the icons, the matching modules (title or operation, case-insensitive, alphabetical)
  as ordinary cards below it; switching one on puts it into the "active modules" group, selecting a group
  closes the search again. Phone check passed 2026-12-30 (`tools/Test-AndroidModuleSearch.ps1`, Fairphone 6).
  Phone check passed 2026-12-30 (Fairphone 6, `tools/Test-AndroidScroller.ps1`, evidence under
  `compatibility/local/android-scroller/`): the exposure card shows the scroller by default, a drag
  changes the value (0,700 -> -0,400 EV) while a single tap does not, a double-tap resets to 0,000; Settings >
  "Slider style" = "Slider" removes the scroller and back to "Scroller" restores it; no crash in logcat.
- **Crop** (owner, 2026-11-03): switching crop on selects "original image"; desktop's 22 aspect presets, no custom entry;
  portrait/landscape toggle; no straightening in crop; editor only via "Edit crop".
- **Highlights**: a RAW edits its existing instance (defaults are sensor dependent); non-RAW gets a clip-mode instance.
  **Lens correction** on a RAW without a lens instance asks the engine for lens defaults (EXIF + Lensfun).
- **Non-RAW images** get neutral base modules (exposure, white balance, color calibration) from dumped desktop defaults;
  a RAW missing those modules in its history keeps them locked.
- **Masks**: see `Roadmap_mask.md` (all coordinates mapped through the engine's own geometry; every group child after
  the first needs a combine bit).
- **Display**: a backlight check and a color-shift warning exist; the dark theme is deliberately not treated as a color
  shift.
- **"Open with"** covers every editable format (RAW and non-RAW). The sidecar is used when the parent folder is
  accessible; otherwise the app offers the system folder picker once, then falls back to read-only single-file open.
- **Zoom** limits like desktop: 1600 % of the image's pixels, double-tap to 100 % and back, sharp zoomed renders.

## Step 1: Establish a desktop compatibility baseline

Done (1a-1c): target pinned to darktable 5.6.2 (`compatibility/darktable-target.json`, scope 5.6.1+), contract and fixture
inventory (`compatibility/fixtures.json`, local photographs stay out of Git), repeatable desktop reference renders with
isolated state and CPU-only processing, recorded hashes and repeatability checks. Fixtures: `sample1` and two Canon
CR2 fixtures with drawn/parametric masks, multiple named instances, custom order and crop/lens/toneequal/denoiseprofile
(`canon-cr2-masks-7894`, `canon-cr2-masks-8136`; IMG_8136 needs the Lensfun database in `install\share\lensfun`).
Desktop references match the engine bit-for-bit; 20 synthetic history fixtures and unknown-module probes exist.
Per-module and per-feature coverage is in `docs/test-coverage.md`, evidence and commands in `docs/compatibility.md`.

Open (1d):

- [ ] Cover Bayer and X-Trans RAWs, plus a format handled through LibRaw.
- [ ] Validate 5.6.1 separately when available; add later releases as tested.
- [ ] Cover legacy migration (older module parameter versions).
- [ ] Obtain a representative multi-source corpus before claiming broad compatibility (20 variants of one photo do not
  satisfy that). A parametric-only mask was not exercised on desktop (the Android M4 proof covers it).

**Exit gate:** a reproducible desktop reference corpus with explicit expected behavior. Broad compatibility claims
require the expanded corpus.

## Step 2: Prove native engine reuse

Complete (2026-10-24). Each milestone had its own evidence gate; details in `docs/native-engine.md`,
`native/host/README.md`, `docs/desktop-source-build.md`, `docs/darktable-fork.md`.

- **2a Audit** of the pinned source (CLI, import/XMP, export, GTK coupling, module ABI) - source evidence, no SDK claim.
- **2b Pristine desktop source build** on Windows; renders match the official 5.6.2 with zero pixel error.
- **2c Host engine and fault-contained worker** (Windows): initialize/open/render/close/shutdown C ABI, versioned
  request/response contract, one request per process, supervisor with captured logs, timeouts, no automatic replay,
  restart after fatal child exit (upstream calls `exit` on several paths; `dt_init` changes signal handlers, so same-
  process reinitialization stays unsupported).
- **2d GTK-free engine**: core `lib_darktable` and all 93 IOP plugins build without GTK (GUI guards, opaque types, exact
  headless inlines; module ABI 25 unchanged; module signatures and 948 introspected fields identical to desktop);
  the GTK desktop build from the same branch renders bit-identically. The same compiler flags matter:
  `BINARY_PACKAGE_BUILD=OFF` (`-march=native`) changed 6.5 % of samples.
- **2e Android toolchain**: NDK r29, CMake 3.31.6 in `droidtable-build\android-sdk`; ABI/API/16 KB alignment verified.
- **2f Cross-build**: 50 dependency libraries via vcpkg (overlay ports for potrace, lensfun, meson/glib; binary cache,
  cold build 252 min vs 1.5 min restore), the engine, 93 plugins and the PNG format; Android patches are minimal and
  documented; RUNPATH entries are stripped and rejected by packaging. On-device renders within the tolerance policy.
- **2g Fork and packages**: public fork `droidtable/darktable`, branch `droidtable/5.6.2`, tags `droidtable-5.6.2-dd.N`
  on the same or later commits, `tools\New-EnginePackage.ps1` (refuses unpublished pins), `tools\Publish-EnginePackage.ps1`.
  GTK-guard helpers live in `tools/engine-port`.
- **2h Engine in the APK**: Android-safe module and resource layout (`EngineResources`, startup diagnostics), unused
  libraries dropped (13, ~75 MB), stripped libraries, debug APK 17.4 MB, `:engine` service with AIDL contract, descriptors
  only across the boundary, service death detected and reported.
- **2i On-device validation**: app-path renders of all fixtures at preview and full size within tolerance, resilience
  (7 bad inputs, read-only output fails in 7 ms), death/restart, timeouts (default 5 min), asset hashes unchanged.

Carried forward to Step 6: app-path latency gap, memory budget, per-device performance. Windows-only suites for 5.6.1,
X-Trans and legacy migration stay open under 1d.

## Step 3: Establish the Kotlin Android shell

Complete (2026-10-24): Kotlin + Jetpack Compose (BOM 2025.04.01, Material 3), `droidtable` namespace, Groovy Gradle,
`PreviewViewModel` over `EngineClient`, rendering off the UI thread, cancel ends the engine process (a native render
cannot be interrupted), SAF open with persisted grants, verified on the Fairphone 6.

## Step 4: Prove sidecar round-tripping

Complete (2026-10-26).

- **4a Contract and oracle**: XMP semantic model (history, `history_end`, per-item fields, masks, order, metadata) in
  `docs/compatibility.md`; semantic comparator `tools/compare_xmp_semantics.py` and policy; no-op and unsupported-
  history policy.
- **4b Host proof**: `dd_host_write_sidecar`, history report, `dd_host_set_module_params`; lossy or unsupported histories are
  rejected before caller-visible output; no-op, exposure and local-contrast edits, masked and custom-order instances all
  reload bit-exact on desktop; no hidden default history on open; the user's sidecar and desktop darktable state are
  never touched (before/after hash guard). Empty import flags with automatic XMP writing disabled caused creator/
  copyright loss; solved by semantic validation of the real `dt_exif_xmp_write` candidate (a synthetic multilingual
  rights field is rejected with status 9).
- **4c Safe save**: `droidtable.storage` (`SidecarValidator`, `SidecarStore`, `SidecarLocation`), see Decisions.
- **4d Android integration**: protocol versions with `RenderRequest.edits` and `writeSidecar`, `EditSession`,
  `SidecarSaveFlow`, `SafSidecarLocation` (siblings need a granted folder, otherwise app-private backups).
- **4e completion / verification (Fairphone 6)**: desktop XMP -> Android no-op -> byte-identical; exposure edit -> saved XMP -> desktop
  reload within tolerance (sample1 mean 36.7/65535, IMG_7894 0.096, IMG_8136 0.70); failure injection (engine killed at
  write, external change = CONFLICT, provider failure half-way = original restored and verified, unsupported history)
  keeps the original intact. Scripts: `tools\Test-AndroidEdit.ps1`, `tools\Test-AndroidEditFailures.ps1`.
  Fixed on the way: the RAW staged name (see Decisions). A locked phone destroys the test activity; unlock it first.

## Step 5: Ship a deliberately small editor

### What exists (2026-12-19)

- **Lighttable**: SAF folder browsing with remembered folder, RAW/sidecar pairing, thumbnails chosen like darktable
  (embedded preview while unaltered, a stored engine render of the current sidecar once altered, re-rendered when the
  sidecar changes, also outside the app; issue #5, 2026-12-27; per-duplicate thumbnails), filters (non-RAW, with/without XMP), duplicates, export (JPEG, PNG, TIFF, PDF, PPM, PFM with
  darktable's options, remembered), Settings (workflow, display backlight check, About with license texts), display
  color-shift warning, "Open with".
- **Lighttable ratings and color labels** (issue #6, 2026-12-28, phone-checked 2026-12-28): stars, reject and the
  five darktable color labels from the tile's long-press menu, shown on the tile, stored in the sidecar exactly as
  darktable stores them (`xmp:Rating`, `darktable:colorlabels`; a foreign `xmp:Label` is read and replaced on a color
  change). A photo without XMP shows darktable's import rating (the camera's EXIF Rating/RatingPercent, else 1 star).
  The Filter dialog adds darktable's rating ranges with counts and the color include/exclude rules with "any/all";
  the filter is remembered. Decisions (owner, 2026-12-28): 1 star without XMP like darktable; the long-press menu is the
  only rating UI. A rating change does not re-render thumbnails (the thumbnail version ignores labels). A photo open in
  the Darkroom cannot be rated (its session would lose track of the file).
- **Darkroom**: incremental preview with status line, histogram/waveform/vectorscope (harmony guide), zoom/pan up to
  1600 % with sharp zoomed renders, snapshots with split comparison (`docs/snapshot-comparison.md`), history panel with
  undo/redo and rewind, compress history, module groups, multi-instance modules ("+" menu: new, duplicate, delete),
  numeric slider entry, module presets (`ModulePresets`), history save through the safe path, mask editor with drawn
  and parametric masks and raster masks (M0-M4, `Roadmap_mask.md`).
- **Modules with controls** (all in the app, engine adapter allow-listed): exposure (auto from a region), local
  contrast, sharpen, white balance, color calibration, color balance rgb, RGB primaries, color equalizer (curve graph),
  color harmonizer, tone equalizer, sigmoid, AgX, filmic rgb, contrast equalizer (atrous), diffuse or sharpen, RGB curve
  and RGB levels (graphs and pickers, 2026-12-29, protocol 24), orientation
  (flip), crop, rotate and perspective (ashift), lens correction, vignette, highlight reconstruction, hot pixels, raw
  chromatic aberrations, chromatic aberrations (rgb), haze removal, astrophoto denoise, denoise (profiled, with wavelet
  curve editor), grain, censorize, blurs, enlarge canvas, graduated density, external raster masks (rasterfile), retouch
  (with wavelet scales), bloom (2026-12-30, engine source allow-listed; phone-verified 2026-12-31 with the local
  dd.57 package: bloom edit applied, sidecar saved and verified, desktop darktable-cli renders the phone-written
  sidecar — evidence `compatibility/local/android-bloom/20261231T103129533Z`),
  and the always-on modules of every RAW import: raw black/white point, demosaic (with capture
  sharpen), input and output color profile (2026-12-28; gamma, the fifth, is hidden in darktable too). Engine tags
  dd.8 to dd.57 each added modules or protocol features; the table of capability
  bits is in `native/host/darkdroid_host.h`.

### Open work

- [x] **Lighttable copy/paste of a photo's edit (issue #7, one photo to one photo)** (2026-12-30): the long-press menu's
  "Copy edit" keeps the source sidecar in memory; "Paste edit" on another tile asks Overwrite (replace the history)
  or Append (merge — the source's last instance per module wins) and writes through the safe sidecar path
  (`SidecarModules.pasteHistory` + `SidecarValidator.validatePaste` + `SidecarStore.savePaste`, 7 JVM tests; host proof
  `tools\Test-HostPasteHistory.ps1` — desktop darktable renders an OVERWRITE paste pixel-identical to the source; phone
  `tools\Test-AndroidPaste.ps1`). Known limit: copying a photo that is open in the Darkroom is refused (close first).
  Remaining issue #7 scope: paste onto several selected photos at once.
- [ ] **Astrophoto denoise "Patch size" does not work as a scroller** (noted 2026-12-29): `nlRadius` is an integer-like
  field (hard 0..10, soft max 4, 0 decimals), so the scroller's window shows only ~1.3 units of range and its snap
  step is a whole unit — dragging jumps instead of gliding, and the hard range beyond 4 is unreachable. It is excluded
  from the scrollers (`SCROLLER_EXCLUDED_FIELD_IDS`) and stays a plain slider until a different control lands
  (a +/- stepper).
- [x] **Owner module checks 1-9 passed on 2026-12-21** (auto exposure, lens correction, vignette, tone equalizer, sigmoid,
  orientation, perspective editor, local contrast/sharpen, WB/calibration/color balance rgb; results table in
  `docs/manual-checks.md`). Mask M4 passed too. The checks beyond modules (backlight/color-shift
  warning, duplicates, export, background export, leaving with unsaved edits, diagnostics) passed by 2027-01-02.
- [ ] **Color-shift warning misses Bedtime mode grayscale** (owner check 2026-12-21, Fairphone 6): Digital Wellbeing's
  grayscale is applied through the system's global saturation (`dumpsys color_display`: "Global saturation: Activated:
  true"), which writes no `Settings` key; with it on, every `DisplayFilter` switch (Night Light, daltonizer,
  inversion, reduce bright colors) is 0. `ColorDisplayManager.isSaturationActivated` needs a system permission, so a
  normal app cannot read it. Only indirect traces exist (the "Schlafenszeit" automatic zen rule, a screen capture).
  Options: a one-time note in the Lighttable/Settings that grayscale modes cannot be detected, a user-set "my display
  is accurate" check, or accept the limit. **Decision (owner, 2026-12-21): accept the limit for 0.1** and mention it in
  the release notes/known limits; not a blocker.
- [ ] **"Open with" is not ready** (owner check 2026-12-21 failed; tracked as enhancement issue #19). Not a blocker for preview
    0.1; fix after the first release. Ask the owner for the failing step before starting work.
- [x] **Tablet/large-screen layout and a real-folder run on a tablet** is out of scope for 0.1.x (owner, 2026-12-31; also C1).
- [ ] **Adding a module to a custom module order** that has no `iop_order_list` entry for it, a module list with
  search, and a generic parameter UI driven by the engine's parameter description (every module so far has
  hand-written Kotlin layouts).
- [ ] **Masking**: tone/color pickers of the color balance rgb luminance graph; M5/M6 close-out in `Roadmap_mask.md`.
- [x] **Unsaved Darkroom edits** (D1, done).
- [x] **CR3 and other non-TIFF containers**: no thumbnails, no EXIF orientation (D2; fixed for the next release, issue #5).
- [x] **Phone check of the always-on RAW module cards** (2026-12-31, Fairphone 6, debug app with engine dd.57, Droidtable
  commit `21401cb`): automated uiautomator suite `tools\Test-AndroidRawModules.ps1`, 29 PASS / 0 FAIL, no FATAL
  EXCEPTION — evidence
  `compatibility/local/android-rawmodules/20261231T182229866Z` (29 checks in `result.txt`, UI dumps, saved sidecars,
  restored originals as `.xmp.bak`). CR2 IMG_8136.CR2: active-modules order (last pipe module on top), the four
  always-on cards (raw black/white point, demosaic, input/output color profile) have NO power switch while Exposure
  does; rawprepare shows Black level 0-3 + White point with scroller sliders (drag 512->3600, double-tap resets to
  neutral 0); demosaic Method menu is Bayer-only (PPG/AMaZE/VNG4/RCD/LMMSE/dual, no X-Trans), AMaZE selectable, capture
  sharpen toggle shows a Radius slider; colorin Input profile menu lists the camera matrix + built-ins (this Canon R6 has
  no enhanced matrix, so 'standard color matrix'), set to sRGB, Working profile 'linear Rec709 RGB', Gamut clipping
  'sRGB'; colorout Export profile 'Adobe RGB (compatible)'; Save XMP verified, pulled sidecar last-history items:
  `demosaic:12:i32:1, colorin:0:i32:1, colorout:0:i32:2, rawprepare:16:u16:0` (params may be gz+base64(zlib) in the XMP);
  export produced `darktable_exported/IMG_8136.jpg`. CR3 Canon_EOS_R6_RAW.CR3: same four cards without switches, Bayer method
  list, PPG selected and saved (`demosaic:12:i32:0`). Windows proof and JVM tests pass as before. Note: the export dialog has no
  profile picker — the export color profile comes from the Output color profile card.
- [x] **Debug battery on the dd.57 debug app** (2026-12-31, Fairphone 6, Droidtable commit `21401cb`): local engine
  package `droidtable-engine-5.6.2-dd.57-arm64-v8a` built with `New-EnginePackage.ps1 -AllowUnpublished` (fork tag
  `droidtable-5.6.2-dd.57` created locally at the unchanged fork commit `1ffa33a`, NOT pushed; pin in
  `compatibility/darktable-target.json` now dd.57 / status "unpublished"; `local.properties` points at the dd.57
  zip). JVM `testDebugUnitTest`: 1311 tests, 0 failures, 9 skipped. Debug APK installed (`Install-AppOnPhone.ps1`).
  Bloom phone check PASS: `op=bloom,params=…,on,save` -> `paramsOutcome=APPLIED op=bloom bytes=12`,
  `save=PUBLISHED published=true`, saved sidecar gained exactly one enabled bloom v1 item with the probe blob
  (history_end 11->12, existing items unchanged), render after edit OK, desktop darktable-cli 5.6.2 renders the
  phone-written sidecar (exit 0) — evidence `compatibility/local/android-bloom/20261231T103129533Z`,
  `droidtable-build\evidence\desktop-bloom-smoke\`. Full battery, all 18 `tools\Test-Android*.ps1` sequentially
  (~57 min, logs in `droidtable-build\evidence\dd57-battery.log` and
  `C:\Users\A538578\AppData\Local\Temp\android-battery-20261231T103532`): 17 PASS — App (6/6 renders within
  tolerance, engine RSS 1.5-2.4 GiB), Backlight, CompressHistory, Death, DisplayFilter, Edit, EditFailures,
  Engine, Focus, Masks, ModuleSearch, Paste (9/9), Region, Resilience, Scroller, Toolchain; Duplicate PASS on
  re-run after removing leftover duplicate sidecars in `/sdcard/Documents/DroidtableLabels` (the first run failed
  only because the leftovers pushed the new tiles off the initial grid view — harness limitation, evidence
  `android-duplicate/20261231T114146391Z`). NoSidecar: 12/13 checks PASS, all pixel checks PASS;
  `createdSidecarIsDesktopDefaultPlusOneEdit` FAILs only on the known 1-2 ulp `channelmixerrgb` default difference
  (ARM vs x86 libm, Step 6 open item; evidence `android-no-sidecar/20261231T112425480Z`). **dd.57 published 2026-12-31:**
  fork tag `droidtable-5.6.2-dd.57` pushed (commit `1ffa33a`), package repackaged from clean Droidtable commit
  `cacbacd` and published with `Publish-EnginePackage.ps1` as a pre-release:
  https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.57, zip sha256
  `cd0902a26e45d73d470c984e73cd7d535a4db06a209bfc4509b1f1ac939ef878`; evidence log
  `droidtable-build\evidence\dd57-publish.log`. 0.1.3 prep: `versionCode` 4 / `versionName` 0.1.3 (`cacbacd`),
  debug APK built and verified (versionName `0.1.3-debug`, embeds the dd.57 package with manifest commit `cacbacd`).
- [x] **Gamma ("display encoding") stays hidden — no UI** (audit 2026-12-31 of the modules the scene-referred workflow
  auto-assigns to every new import). That set is rawprepare, demosaic, colorin, colorout, gamma, flip, temperature,
  highlights (`default_enabled` in `_dev_add_default_modules`, develop.c) plus the builtin auto-apply presets exposure
  ("scene-referred default", RAW), channelmixerrgb (matrix cameras), flip ("auto") and the chosen workflow's tone
  mapper (sigmoid/filmicrgb/agx); evidence: the engine's default sidecar
  `compatibility/local/android-no-sidecar/20261230T121225118Z/created.xmp` and the pinned source. All of them already
  have cards (`EDITABLE_OPERATIONS`, `MODULES` in DarkroomModel.kt) except gamma. **Decision (owner, 2026-12-31):
  keep gamma hidden** — upstream flags it `IOP_FLAGS_HIDDEN` with `hide_enable_button` and provides no `gui_init`,
  no `commit_params` and no `reload_defaults`; its `gamma`/`linear` params are never read by any code, so there is no
  desktop UI to port and no slider to build. gamma stays out of `EDITABLE_OPERATIONS`; it renders from the sidecar
  and appears only as a history step, never as a module card — exactly like desktop.
- [x] **Ratings and color labels on the phone** (issue #6, Fairphone 6, 2026-12-28): menu, tile badges, filter
  dialog with counts and color include/exclude, filter kept across a restart, first rating (reject) of a CR3 without
  XMP (engine default sidecar), a Darkroom edit save keeping rating and labels, and darktable-cli on the PC reading the
  phone-written sidecars (`4_red,green`, `-1_`). The phone-written CR2 sidecar differed from the original only in
  `xmp:Rating` and the `darktable:colorlabels` block.
- [ ] **Sidecars with a foreign `xmp:Label` cannot be saved by the engine** (found 2026-12-28, predates #6): darktable's
  writer adds `darktable:colorlabels` derived from the label, which the host's semantic check refuses ("Native
  candidate changes unapproved XMP state"). A color change in the app removes the foreign label and unblocks the file.
  Fix needs the host's expected model to allow exactly that derived sequence (engine change, new dd tag).
- [ ] **Sharpen and local contrast verified against desktop on the device** (D7).
- [ ] **Display-referred cleanup** (Decisions): remove "display-referred (legacy)" from the workflow list.

### Open design questions (carried over from the previous roadmap's §5.0, still not decided)

- Control panel style in the Darkroom: side panel, bottom sheet or tool strip (the portrait rule — the controls area
  never exceeds 50 % of the screen height — already binds).
- Progress indication and a low-quality preview while a full render runs.
- Dark theme only, or also a light theme.
- How an unsupported edit is shown (the standing rule: a module without Android controls must still render correctly
  or trigger an explicit unsupported-edit warning — never silently omit it).
- Which Lighttable operations ship first (see F3 for ratings/labels/tags).

### Rotate and perspective: open differences to desktop darktable 5.6.2

The rotation part and the perspective part (manual sliders, structure lines/rectangle/automatic detection, fit buttons,
full-screen perspective editor) are done and the owner's check passed 2026-12-10. The perspective fit and LSD line
detection are Kotlin ports of `ashift.c`/`ashift_lsd.c` checked against golden values from desktop's C compiled
verbatim (`AshiftFitTest`, `AshiftGeometryTest`). Fix these, then strike them:

- [x] Lens model defaults: desktop sets `f_length`/`crop_factor` from EXIF. Fixed 2027-01-01: a photo without ashift in
  its history takes the engine's `reload_defaults` (dd_host_module_defaults) as the absent module's params after the
  first preview (`DarkroomModel.wantsAshiftDefaults`/`adoptAshiftDefaults`).
- [x] Drawn lines are saved: fixed 2027-01-01 (protocol 25, engine dd.58). Edited drawn lines and quad go into
  `last_drawn_lines`/`last_quad_lines` on the editor's accept and are restored when their structure button opens, like
  `_draw_save_lines_to_params`/`_draw_retrieve_lines_from_params`. The engine maps between the editor's input fractions
  and desktop's stored reference on desktop's own preview pipe (F mipmap, PREVIEW type; `dd_host_ashift_points`).
  Desktop saves on every release (one history item each); the app saves once per accept.
- [x] Automatic structure runs on ashift's linear input buffer: fixed 2027-01-01 (protocol 25, dd.58). The engine
  writes the preview pipe's ashift input (desktop's `g->buf`, `dd_host_ashift_input`) and the app runs its LSD port on
  it with the raw gamma; without the engine buffer it falls back to the display render.
  Host proof `tools/Test-HostAshiftStructure.ps1` ALL PASS (sample1, 8136 with lens).
- [x] Accepted difference (owner 2027-01-02): LSD port details: desktop's `exit()` paths, uninitialised reads, multithreaded grid sums, `rand()` vs
  `java.util.Random`, fast-math differences.
- [x] Log slider curves (focal length, aspect adjust): moved to enhancement issue #21 (2027-01-02). The rotation slider shows its unit ("Rotation (°)", 2027-01-02); its sign (desktop shows -param) is an accepted difference (owner 2027-01-02).
- [x] "Original format" crop adjustment drag on the canvas: moved to enhancement issue #20 (2027-01-02).
- [x] Accepted, expected behavior (owner 2027-01-02): interaction model: desktop edits on the main canvas with module focus; the app uses separate full-screen editors.
- [x] Accepted as is (owner 2027-01-02): detected-line selection (desktop's rectangle select, right-click variants), small drawing differences (zero-length
  lines, clamping, the 50-line warning), and fit while the module is off (desktop queues the job).

### Platform findings worth keeping

- DocumentsUI refuses to grant a tree that overlaps an existing persisted grant; the app releases the old grant in
  `DarkroomViewModel.prepareFolderPick()` before launching the picker. A stale `com.android.externalstorage` process
  can hide every document (environmental; force-stopping the provider fixes it).
- "Open with" MediaStore URIs are mapped to a storage path through `_data`/`volume_name`/`relative_path`; a granted
  ancestor is used directly (`ExternalOpen.isCoveredBy`); `pathPattern` is a simple glob, so each extension needs a
  lower- and an upper-case pattern. See C3 for the limits.
- A non-RAW image without a readable EXIF orientation resolves "auto" to no orientation, exactly like the engine.
- Desktop and engine defaults of `channelmixerrgb` differ by 1-2 ulp (libm, ARM vs x86);
  `Test-AndroidNoSidecar` should tolerate them (Step 6).

**Exit gate:** one RAW + desktop XMP -> Android preview -> exposure adjustment -> saved XMP -> correct desktop reload,
followed by the broader compatibility suite. The first part is met; the broader suite is Step 1d.

Limit the control surface before limiting rendering support. A module without Android controls must still render
correctly or trigger an explicit unsupported-edit warning. Never silently omit it.

## Step 6: Optimize and maintain

- [ ] Measure preview/export latency, peak native memory and thermal behavior on named physical devices before setting
  product performance budgets (preview B1/B2/B5).
- [x] **App-path latency gap: not an engine or service problem (re-measured 2026-12-19, dd.53, Fairphone 6).** The 2i
  gap (1.5-4x) was caused by the test conditions: the harness ran with the phone locked/screen off, which puts the whole
  app, including `:engine`, in Android's background cgroup (`cpuset:/background`, `cpu:/background`, about 1 busy core
  instead of 8). With the screen on and the app in the foreground the app path equals the shell tool: sample1 full
  25.1 s vs 26.0 s (shell), IMG_8136 full 18.1 s (2i: 67 s), IMG_7894 full 42.1 s (shell 43.3 s), sample1 preview 2048 px
  7.1 s vs 8.6 s. Locked phone:
  sample1 full 166 s (6x). Remaining consequence, tracked as a new item below: a long render or export is up to 6x
  slower once the user leaves the app or the screen turns off. Test scripts must run on an unlocked, awake phone
  ("Stay awake" on); the speed numbers in `docs/native-engine.md` "Step 2i: app-path renders" are screen-off numbers.
- [ ] **Long renders and exports in the background** (found 2026-12-19; owner, 2026-12-19: slow in the background is
  acceptable, the user is not working). Speed is therefore not the issue; what remains is robustness: (1) the engine
  request timeout (default 5 min) must not end a legitimate export that is slow because the app is in the
  background (sample1 full took 166 s locked; a 50 MP RAW or a heavy history can pass 5 min) - make the timeout
  progress-based or scale it; (2) Android may kill the cached `:engine` process (about 2 GB RSS, first victim of the
  low-memory killer) or freeze it, so an export started and then backgrounded can fail or stall - verify with the screen
  off and another app on top, and make the failure explicit and retryable; (3) a foreground service would fix both but
  adds a notification and is only needed if (1) and (2) turn out to be real. No foreground service without the owner's
  decision. Owner check 2026-12-21: a full export survived app switch plus 1 and 3 minutes screen-off on the
  Fairphone 6 (risk (2) not seen there); the 5-minute timeout (1) is still untested for 50 MP RAWs and heavy histories.
- [x] Incremental preview (2026-10-30): persistent pixelpipe with cache, edits mirrored into it, reprocessing only from
  the first changed module; non-HQ preview path; coalesced scheduler that never cancels a running render. Edits of an
  early module (white balance) still reprocess almost everything; a details mask invalidates the cache every render.
- [x] Zoomed view (2026-12-09): while magnified the engine renders only the visible rectangle on a second cached pipe
  (dd.50, protocol 19, `docs/native-engine.md` "Zoomed view").
- [ ] Preview scaling, caching, render scheduling and memory limits. Peak engine memory is 1.5-2.4 GiB per render
  (50 MP RAWs); Windows peaks are within 4-13 % of Android (IMG_8136: Android 0.7 GiB higher, cause unknown).
- [ ] Reduce download and install size further (audit lensfun, themes, watermarks, desktop-only resources; App Bundle
  with asset packs for Google Play; keep `compatibility/engine-excluded-libraries.json` current).
- [ ] Exercise repeated open/render/close cycles and lifecycle interruptions.
- [ ] GPU acceleration only after CPU correctness. Probe 2026-11-13 (Fairphone 6, Adreno 810): `libOpenCL.so` is loadable
  (declare `uses-native-library` with `required=false`), OpenCL 3.0, images yes, 1024 MB max allocation, fp16. Not yet
  checked: whether darktable's kernels compile, CPU/GPU tolerance, speed against CPU+OpenMP.
- [ ] Automate reference comparisons and desktop/Android round-trip tests.
- [ ] **Rework the automated device suites** (started 2026-12-02; fail-fast crash detection and 512 px defaults done). A
  healthy pass of the 16 phone suites is about 50-55 min. Open: split smoke from full-size runs, run in parallel on two
  devices or an emulator, per-suite time budgets, make `Test-AndroidNoSidecar` tolerate the known 1-ulp channelmixerrgb
  difference.
- [ ] Require the compatibility suite for every pinned darktable upgrade.
- [ ] GPL distribution (notices, corresponding source, dependency licenses): About screen with all licenses is done
  (2026-12-11); the engine package carries 36 license files and `SOURCES.md`. Open: release build/signing, mirroring the
  dependency source archives, the repeatable checklist in `docs/release.md` (A4).

## Upstream references

- Pinned release: https://github.com/darktable-org/darktable/releases/tag/release-5.6.2
- Pinned source: https://github.com/darktable-org/darktable/tree/20891f6c6fa7be995e5bf9dff9d1ee5062051773
- CLI source: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/cli/main.c
- Build dependencies: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/CMakeLists.txt
- XMP implementation: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/exif.cc
- Exposure module: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/iop/exposure.c
- CLI manual (development; verify options against the pinned release):
  https://docs.darktable.org/usermanual/development/en/special-topics/program-invocation/darktable-cli/
- Sidecar manual (development; features may differ from the pinned release):
  https://docs.darktable.org/usermanual/development/en/overview/sidecar-files/sidecar/

Treat checklist items as complete only when their stated evidence exists.
