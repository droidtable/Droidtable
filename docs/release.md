# Release checklist — GPL-compliant distribution

How to ship a Droidtable release. The APK natively links the GPL-3.0-or-later
darktable engine and Droidtable's own GPL code, so every distribution must carry
the license texts and notices and offer the corresponding source of everything
linked into the binary. The rules exist in `ROADMAP.md` (Step 2g/2h, Step 6
"GPL distribution compliance"), `docs/darktable-fork.md` (fork, tags, packages)
and `docs/native-engine.md` (package layout); this file is the single repeatable
checklist. Run it top to bottom for every release.

Status 2026-12-18: notices and engine-side source are in place (About screen,
engine package `licenses/` + `SOURCES.md`, public repos). **Open:** the release
build type and signing (item 1.1) and mirroring the dependency source archives
(item 4.3).

Releases (evidence):

- **0.1.2** (2026-12-28, pre-release): https://github.com/droidtable/Droidtable/releases/tag/v0.1.2. Tag `v0.1.2` =
  `93ff230`; Lighttable thumbnails like darktable (#5, closed), ratings and color labels with filters (#6, closed),
  memory limit setting. `droidtable-0.1.2.apk` sha256 `ab0c048e...0c3059d` (re-downloaded and matched),
  `versionCode` 3, built from the `release-worktree` checkout of the tag with engine `dd.55`, signed with the 0.1.0 key
  (certificate SHA-256 `132c25c7...98794c`), `zipalign -c -P 16` OK, 36 license files + `SOURCES.md` in the APK. Engine
  `dd.55` published (https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.55, built from clean
  Droidtable commit `09f3e8f`). Dependencies unchanged, so `sources-0.1.0` still applies. Checks: 1245 JVM tests green;
  phone checks of #5, #6 and the memory setting with debug builds; 0.1.1 -> 0.1.2 upgrade of the release build on the
  Fairphone 6 keeps the folder grant and renders. Open and listed as known limits: #4, foreign `xmp:Label` saves.

- **0.1.3** (2026-12-31, pre-release): https://github.com/droidtable/Droidtable/releases/tag/v0.1.3. Tag `v0.1.3` =
  `e842831`; `droidtable-0.1.3.apk` sha256 `a72c27afe66deab64175b9e2680f9b8f9025f7e5d2ccf2436ef920cb92656b7a`,
  `versionCode` 4, built from the `release-worktree-v013` checkout of the tag with engine `dd.57`, signed with the
  0.1.0 key (certificate SHA-256 `132c25c7...98794c`), `zipalign -c -P 16 4` OK, 36 license files + `SOURCES.md` in
  the APK (SOURCES.md names packaged commit `cacbacd` + the pinned source zip and the dependency mirror). Engine
  `dd.57` published 2026-12-31 (https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.57, zip
  sha256 `cd0902a2...9ef878`, built from clean Droidtable commit `cacbacd`). Dependencies unchanged, so
  `sources-0.1.0` still applies. Checks: 1311 JVM tests green on the tag (0 failures, 22 skipped); 19 phone
  suites green on the dd.57 debug build of the same code (Fairphone 6; battery + raw-modules 29/29); release APK
  verified (badging 0.1.3/4, V2 signature, 16 KB alignment, license payload, engine manifest dd.57/published).
  Release-APK on-device smoke test not run (phone detached at release time; debug build of the same code was
  phone-verified). Release notes: `docs/release-notes-0.1.3.md`. Known limits: #3, #4, foreign `xmp:Label` saves;
  tablets out of scope for 0.1.x (owner 2026-12-31).

- **0.1.1** (2026-12-25, pre-release): https://github.com/droidtable/Droidtable/releases/tag/v0.1.1. Tag `v0.1.1` =
  `9d35722`; minimum Android lowered to 14 (API 34). `droidtable-0.1.1.apk` sha256 `59b56ef9...08ac1e`
  (re-downloaded and matched), `versionCode` 2, built from the `release-worktree` checkout of the tag, signed with the
  0.1.0 key (certificate SHA-256 `132c25c7...98794c`), `zipalign -c -P 16` OK, 36 license files + `SOURCES.md` in the
  APK. Engine `dd.54` published (https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.54, zip
  sha256 `5080ae0b...930cf0`); its `SOURCES.md` now links the dependency mirror (closes the 5.2 gap). Dependencies
  unchanged, so `sources-0.1.0` still applies. Checks: 1182 JVM tests green; engine fixtures pass on the Fairphone 6
  and are pixel-identical to dd.53; 0.1.0 -> 0.1.1 upgrade on the phone keeps settings and renders; Android 14
  emulator only up to the Lighttable (see `docs/native-engine.md`, "Minimum Android 14").

## 0. Decide the channel (once per release line)

- [x] **Decided 2026-12-21 (owner):** first a signed APK as a GitHub release,
      linked from the project website; Google Play (AAB, Play App Signing, 200 MB
      base limit — see ROADMAP Step 6 "Reduce download and install size") later.
      Until then do nothing that blocks Play: same package name, one release
      signing key (later registrable as the Play app signing key so sideloaded
      installs update in place), strictly increasing `versionCode`, 16 KB aligned
      native libs, build able to produce an AAB. Either way the source
      offer in item 4 is required; Android has no tivoization problem because
      users can install modified builds alongside.

## 1. Code preconditions

- [x] **1.1 Release build type and signing (done 2026-12-21).** `release` buildType in
      `app/build.gradle`: R8 and resource shrinking off for the first previews, signed with
      the key from `keystore.properties` (default `D:\privat\Programming\droidtable-build\keys`,
      outside the repo; override with `-Pdroidtable.keystoreProperties=<path>`).
      Verified with `apksigner verify --print-certs` and `zipalign -c -P 16`.
- [ ] 1.2 `versionCode`/`versionName` in `app/build.gradle` are `1` / `0.1.0`
      (done 2026-12-21, scheme 0.MINOR.PATCH, `versionCode` +1 per release). Still
      open: the release-notes text with the engine/darktable version and limits.
- [x] 1.3 `.\gradlew.bat testDebugUnitTest` green (1182 tests, 0 failures, 9 skipped, 2026-12-23, commit `90fcf2c`).
- [ ] 1.4 The 16 `tools\Test-Android*.ps1` phone suites pass on the Fairphone 6
      against a debug build of the same commit, and the owner's phone check passed.
- [x] 1.5 Engine pin is published (verified 2026-12-22): `engineSource.status` is `"published"` and the fork serves
      the tag `droidtable-5.6.2-dd.53` at the pinned commit `1ffa33a`. **But the fork has a GitHub release only for
      `dd.40`;** the dd.53 package release (zip, `.sha256`, `manifest.json`, `SOURCES.md`, source zip) is still to be
      published with `tools\Publish-EnginePackage.ps1` (item 4.2). The dd.53 package built on 2026-12-15 recorded a
      dirty Droidtable tree and the publisher refuses it; it was repackaged on 2026-12-22 from clean commit `7f511ed`
      (`New-EnginePackage.ps1 -SkipBuild`, sha256 `6d0bc709...4c13be`, `dirty: false`). Repackage again only if
      the Droidtable commit that should be named in `SOURCES.md` changes.

## 2. Tag and build from the tag

- [x] 2.1 Commit everything, `git status` clean.
- [x] 2.2 Tag the release commit on the public repo and push the tag:
      `git tag -a vX.Y.Z <commit> -m "Droidtable vX.Y.Z"` + `git push origin vX.Y.Z`.
      The public repo `github.com/droidtable/Droidtable` is itself corresponding
      source at this tag.
- [x] 2.3 Build from a clean checkout/worktree of the tag (never from a dirty
      tree): `git worktree add <dir> vX.Y.Z`, set `droidtable.enginePackage` in
      `local.properties` to the published engine zip, then
      `.\gradlew.bat assembleRelease` (or `bundleRelease` for Play).
- [x] 2.4 Record the artifact's SHA-256 (`Get-FileHash`).

## 3. Verify the license/notice payload inside the built APK

The build packs these assets (`app/build.gradle` `prepareEngine` /
`generateEngineLayout` / `prepareAbout`):

- `assets/droidtable-engine/licenses/**` — 36 files: `darktable/LICENSE`,
  `droidtable/COPYING`, `dependencies/<port>/` copyright files (the packaging
  fails closed when none are found), `android-ndk/NOTICE.toolchain`,
  `lensfun-database.txt` (CC BY-SA 3.0)
- `assets/droidtable-engine/SOURCES.md`, `manifest.json`, `layout.json`, `share/**`
- `assets/about/Apache-2.0.txt`, `assets/about/CC0-1.0.txt`

- [x] 3.1 List the APK's assets and check every group above is present:

  ```powershell
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  [IO.Compression.ZipFile]::OpenRead((Resolve-Path app\build\outputs\apk\release\app-release.apk)).Entries |
    Where-Object { $_.FullName -like 'assets/*' } | Select-Object -ExpandProperty FullName
  ```

  (`unzip -l <apk>` works too.)
- [x] 3.2 (owner passed 2026-12-22) Open the app on the phone: Settings > "About Droidtable and licenses"
      shows the GPL notice, app and engine versions, `SOURCES.md` as
      "Corresponding source", and every component's license text
      (`AboutLoader`/`AboutTest` cover the loading; the phone check covers the UI).
- [x] 3.3 The packaged `SOURCES.md` points at the Droidtable repo tree URL and
      the source archive for the packaged commit, the fork tag for the engine,
      the vcpkg commit and the NDK version (since 2026-12-18 the repo URL is
      included).

## 4. Publish the release with its corresponding source

- [x] 4.1 (pre-release published 2026-12-22: https://github.com/droidtable/Droidtable/releases/tag/v0.1.0, assets droidtable-0.1.0.apk + .sha256) Create the GitHub release on `droidtable/Droidtable` at tag `vX.Y.Z`
      and attach the artifact: `app-release.apk` (or `app-release.aab`) + its
      `.sha256`. GitHub's automatic source zip of the tag is the app source.
- [x] 4.2 (done 2026-12-22: https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.53, 4 assets, built from Droidtable commit `7f511ed`) Attach (or link) the engine package release on the fork tag
      `droidtable-5.6.2-dd.NN`: the zip + `.sha256` + `manifest.json` +
      `SOURCES.md` + `<package>-droidtable-source.zip` — already published as a
      pre-release by `tools\Publish-EnginePackage.ps1` when the pin was published.
- [x] 4.3 **Mirror the dependency source archives (done 2026-12-22).** Owner chose one archive repo
      over forks (16 of the libraries are not on GitHub). `droidtable/droidtable-dependency-sources`
      holds a README, `vcpkg.json`, the overlay ports, and release `sources-0.1.0` with 34 unmodified
      archives (206 MB) plus `SHA256SUMS`. The archives came from `vcpkg install --only-downloads`
      (SHA512-checked by vcpkg); host-only build tools were left out. Add a new release for each
      Droidtable version that changes a dependency, and link it from `SOURCES.md` and the release notes.
      Original text: The shipped `.so`s
      link the ~32 vcpkg dependencies, so their exact sources belong to the
      corresponding source. Build a sources bundle from the pinned vcpkg commit's
      port tree (`droidtable-build\vcpkg`) plus each port's upstream source
      archive (with hashes), or publish a written offer valid for three years.
      Until then, do not distribute the APK.
      Survey 2026-12-22 (`vcpkg\ports` at `67972e9` plus the overlay ports glib, lensfun, potrace, vcpkg-tool-meson):
      35 target libraries, all from public upstreams (about 13 GitHub, 4 GitLab, 5 GNOME, 3 GNU, 2 SourceForge, others
      direct). The portfile of each names the archive and its SHA512, so a mirror can be fetched with
      `vcpkg install --only-downloads` and checked against those hashes. The vcpkg download cache holds only
      tools, so the source archives must be downloaded again.
- [x] 4.4 Set the GitHub repository's license metadata to GPL-3.0-or-later
      (done 2026-12-19, commit `bde8279`). GitHub has no license settings toggle —
      it detects the license from the `LICENSE`/`COPYING` file text, and the About
      sidebar showed "Other" only because the custom short notice in `LICENSE` was
      not a recognized license text. `LICENSE` now carries the full GPLv3 (identical
      to `COPYING`); the custom notice is preserved as `LICENSES/NOTICE.txt`.
      Evidence: repo API license went from `other`/NOASSERTION to "GNU General
      Public License v3.0"; the text's "or any later version" clause makes it
      GPL-3.0-or-later.

## 5. GPL compliance review (before announcing)

- [x] 5.1 (verified 2026-12-23 against the published `droidtable-0.1.0.apk`, sha256 `066adf54...069c5f`, matches the
      `.sha256` asset) License text and copyright notices ship with the distribution: `COPYING`
      in the repo and in the APK assets (byte-identical to `v0.1.0:COPYING`), About screen reachable (owner check 3.2),
      36 files under `assets/droidtable-engine/licenses/`, `assets/about/*`, repo license detected as GPL-3.0.
- [x] 5.2 (verified 2026-12-23) Corresponding source covers every linked component: app
      (repo@tag `v0.1.0` = `0ed30f1`), engine (fork tag `droidtable-5.6.2-dd.53`, commit `1ffa33a`), host
      adapter/build scripts/source zip (Droidtable `7f511ed`, `-droidtable-source.zip` asset), dependencies
      (item 4.3: 34 archives, all match `SHA256SUMS`; every `.so` in the APK maps to a mirrored archive and a
      shipped copyright file), C++ runtime/OpenMP (NDK 29.0.14206865 named in `SOURCES.md`, `NOTICE.toolchain` shipped),
      Lensfun database (`lensfun-database.txt`: CC BY-SA 3.0 + source URL). Known gap, accepted: the packaged
      `SOURCES.md` does not name the dependency mirror (the engine package is not repackaged for text); the release notes
      and the mirror README link both ways. Add the mirror link to `SOURCES.md` at the next engine package.
- [x] 5.3 (done 2026-12-23) No further restrictions are imposed on recipients; the build is
      modifiable and reinstallable on device: README "Rebuild and install a modified release" explains the engine
      package, own signing key and uninstall step; no obfuscation (R8 off), no tivoization.
- [x] 5.4 (verified 2026-12-23) Dependency license list re-checked: the dd.53 package manifest has `elfChecks.closureSatisfied`
      true over 142 files, no excluded library from `compatibility\engine-excluded-libraries.json` is in the APK, and
      all 32 license folders cover the shipped libraries. The package has not changed since the 2026-12-22 repackage.
      Evidence: `droidtable-build\evidence\release-0.1.0-review`.

## 6. Post-release bookkeeping

- [ ] 6.1 Update the "First public preview" section (items A1-A5) in `ROADMAP.md` with the evidence:
      tag, release URL, artifact hashes, evidence directories.
- [ ] 6.2 Treat checklist items as complete only when the stated evidence exists
      (standing ROADMAP rule).
