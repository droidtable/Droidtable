# Desktop compatibility baseline

## Target

The desktop compatibility scope is **darktable 5.6.1 or later**.
`compatibility/darktable-target.json` records this minimum separately from the
initial native engine baseline and immutable upstream source revision, which
remain pinned to `release-5.6.2`.

At the user's request, assume 5.6.1 compatibility for planning while using 5.6.2
for all current execution. This is untested, not a verified 5.6.1 pass; no 5.6.1
installation is currently available. Later desktop releases remain in scope,
not automatically verified. Maintain a release-specific compatibility matrix. The three
private fixtures pass 5.6.2 desktop repeatability checks, render bit-identically through
the GTK-free engine on x86, and render on Android within the tolerance policy in
`compatibility/comparison-policy.json`. Sidecar round-tripping is not validated yet
(Step 4). Reject unsupported histories without overwriting
them, even when their producing desktop release meets the minimum version.

The release version identifies a desktop installation; the source commit pins the
future native port. Version text alone does not prove that a locally built binary
has unmodified source or identical dependencies. Record binary provenance too.

## Initial contract

1. Supported desktop RAW/XMP histories must render using the pinned native core,
   not a Kotlin reconstruction of module parameters.
2. A no-op Android round-trip must preserve supported history, active history
   position, module instances and versions, pipeline order, blending, masks,
   supported metadata, and referenced resources.
3. An Android exposure change must reopen correctly in each desktop release for
   which round-trip support is claimed, including the 5.6.1 minimum. If the native
   writer produces state an older release cannot read, block that save rather than
   silently breaking backward compatibility.
4. XML formatting and property ordering may change; semantic and rendering
   equivalence matter. Output-image hashes identify artifacts, not cross-platform
   visual equivalence.
5. Unsupported modules, migrations, versions, or required external resources must
   produce explicit errors and must not overwrite the original sidecar.
6. Do not claim universal older/newer-version compatibility. Keep legacy migration
   fixtures and negative cases explicit.

XMP contains versioned native parameter blobs, not simply portable slider values.
History sequence and pipeline order are different. Masks and blending are part of
the edit. Native darktable code should own their interpretation and serialization.

Development darktable versions may also use `.dtdata` companion files for some
edits. Check the pinned release before assuming such files are required or
supported; do not silently drop required companion data.

## Local fixture layout

Keep original photos private and out of Git unless distribution rights and
publication have been explicitly approved. The entire `compatibility/local/`
directory is ignored. Create it when actual assets are available:

```text
compatibility\local\
    inputs\
        bayer-basic\
            original.<raw-extension>
            original.<raw-extension>.xmp
    references\
        bayer-basic\
    runs\
        <run-id>\
```

`compatibility/fixtures.json` is a tracked inventory of planned cases, not a
passing test suite. Change a case from `planned` to `available` only after checking
its assets and adding:

- `rawPath` and `xmpPath`, relative to `compatibility/local/`;
- `rawSha256` and `xmpSha256`;
- `createdWithVersion` for the sidecar;
- `provenance` describing asset ownership or a distribution license, without
  personal details;
- `companions`, including relative paths and SHA-256 hashes, if required.

Paths must resolve inside the ignored local directory. Record camera/sensor and
decoder coverage when verified; do not infer decoder selection from file extension.
Use only owned assets or appropriately licensed samples. Do not download arbitrary
photographs or upload fixtures to third-party services.

## First runnable substep: one desktop reference

Current local setup:

- The user-supplied installation's `darktable-cli` reports 5.6.2.
- `docs\sample1.cr2` and `docs\sample1.cr2.xmp` were copied into the ignored
  local fixture directory and registered as `canon-cr2-sample1`.
- The CR2 header and XML parse successfully. The XMP has 11 enabled history
  entries, including exposure and sigmoid. Its `xmp_version=5` is a serialization
  version, not evidence of the desktop version that saved it.
- The user confirmed that darktable 5.6.2 last saved this sidecar and authorized
  use of both assets for local testing only. Do not publish or redistribute them.
  This is user-confirmed provenance, not version metadata extracted from the XMP.
- Original files in `docs` are also ignored and were left unchanged.
- Two further user-supplied pairs with masks, multiple instances and a custom
  module order, `docs\IMG_7894.CR2` and `docs\IMG_8136.CR2` with their XMPs,
  are registered as `canon-cr2-masks-7894` and `canon-cr2-masks-8136` under the
  same private, local-only terms. Per-module coverage is in
  [test-coverage.md](test-coverage.md).

Use a copy of the photo and sidecar, not the user's working library.

### Windows runner

Run from the repository root in Windows PowerShell:

```powershell
.\tools\Render-DesktopReference.ps1 -DarktableCli 'D:\privat\Programming\darktable\bin\darktable-cli.exe'
```

The runner requires Windows WPF imaging assemblies for decoded PNG comparison.
It verifies inventory hashes, enforces the minimum CLI version, rejects companion
fixtures it cannot yet handle, stages separate input copies, and exports twice
with fresh configuration, cache, temporary, and in-memory library state.
Exports are CPU-only 16-bit RGB PNG, built-in sRGB, relative colorimetric intent,
high-quality resampling, no upscaling, and at most 2048 pixels per dimension.

Each ignored run directory contains commands, exit codes, stdout/stderr, timings,
installation-resource and adjacent runtime-DLL hashes, and `result.json`. The
`native-binaries.json` manifest identifies the core and module DLLs by installation-
relative path, SHA-256, and available file/product version information.
`result.json` records OS, process architecture, logical processor count, PowerShell
and CLR versions, CLI/core hashes, and the planned source baseline.

Each render starts from the installation's shipped `darktablerc`, with explicit
CPU-only, no-sidecar-write, and 16-bit PNG settings. Its exact supplied configuration
is saved as `effective-darktablerc.txt`, with its hash and CLI-level overrides in
`effective-settings.json` and `export.command.json`. These describe the controlled
input settings, not a dump of every internal configuration mutation during rendering.
Pixel hashing uses 64-row blocks to avoid an additional full-image pixel buffer.

Retain these ignored directories locally as evidence. Binary/resource inventories
identify this installed build; they do not establish reproducible compilation from
the planned source commit or enumerate every Windows system dependency loaded at
runtime. Cross-machine reproducible builds remain a separate native-port concern.

The output argument is a relative filename with the render directory as process
working directory: darktable's filename-template handling stripped backslashes
from an absolute Windows output argument during initial setup.

Use `-MaxDimension 0` to request full-resolution exports:

```powershell
.\tools\Render-DesktopReference.ps1 -DarktableCli 'D:\privat\Programming\darktable\bin\darktable-cli.exe' -MaxDimension 0
```

### Completed Step 1c evidence

On 2026-10-19, the updated runner produced two matching full-resolution exports
and two matching previews using darktable 5.6.2. Both use 16-bit RGB (`Rgb48`).

| Mode | Decoded dimensions | Pixel SHA-256 (both exports) |
| --- | --- | --- |
| Full resolution | 8726 x 5840 | `50217a0e0a55ef50cace796a0b2975513d7392b1f7e837676b16a998856753f4` |
| Preview | 2048 x 1370 | See the preview run's `result.json` |

Evidence directories, relative to `compatibility\local\runs`:

- Full resolution: `20261019T110445867Z-f2a17e418e5148b5870e49f8609d583f`.
- Preview: `20261019T110910229Z-64e44d3e9de142218e05e456913dc6a8`.

Full-resolution export subprocesses took approximately 46.9 and 45.1 seconds,
excluding installation hashing and decoded-pixel comparison. The native inventory
contains 164 core/module DLLs. PNG file hashes differed while decoded pixels
matched, so comparison correctly uses decoded pixels rather than the container.
Original and staged fixture hashes remained unchanged, and the supplied originals
in `docs` were independently rechecked.

Step 1c is complete for this fixture and installed desktop build. This establishes
repeatability, not Android correctness, sidecar round-tripping, 5.6.1 support, or
coverage of other cameras and histories. Those remain later roadmap tasks.

### Step 2b: source-built desktop comparison

On 2026-10-19 the unmodified pinned 5.6.2 source was built with MSYS2/UCRT64
GCC/G++ 16.2.0. The separate source-built CLI produced two matching RGB48 exports
at each reference resolution. Its 2048 x 1370 preview and 8726 x 5840 full export
also matched the installed-binary Step 1c references exactly: zero changed
samples, maximum error, mean absolute error, and RMSE.

Source-built run directories under `compatibility\local\runs`:

- Preview: `20261019T134244038Z-b493e1ed2be2401583537a904c51ee49`.
- Full resolution: `20261019T134334137Z-a469d280156b4b0384b2fa8da43e8eae`.

Build/provenance records and cross-build metrics are in
`D:\privat\Programming\darkdroid-build\evidence`. See
[the source-build runbook](desktop-source-build.md) for exact configuration and
evidence filenames. Original inputs remained unchanged. This establishes the
Step 2b desktop baseline for this fixture, not cross-architecture equivalence
or broader sidecar compatibility.

### Step 2c: first in-process host adapter

The first C-ABI adapter under `native\host` renders through the real native
pipeline without launching the CLI. Its completed evidence is under
`compatibility\local\host-adapter\20261020T070147659Z-4dd9194da87849a38b14a2c6e9272bce`.
Two original preview cycles, two full-resolution cycles, and two changed-sidecar
preview cycles match their corresponding source-built CLI references exactly:
zero changed samples, maximum error, and RMSE. The changed-sidecar case sets
`history_end` to 10 and produces a measurably different image from the original,
demonstrating that the explicitly selected XMP is used.

Unlike upstream CLI's Step 1d probes, this adapter explicitly rejects unknown
operations and future versions. Additional probes cover legacy module versions,
future blend versions, invalid parameters/sequences, unsupported instances,
missing XMP, and malformed XML. Rejected cases produce no PNG. Handles,
duplicate-open/overwrite/shutdown misuse, and repeated image lifecycles are
exercised; original inputs remain unchanged.

This is a deliberately narrow first slice: legacy versions, masks, multiple
instances, and custom ordering are rejected. Initialization now checks required
bundled resources/module directories and PNG format loading; API failures include
a stage and decoder failures include darktable's numeric load status when
available. Failed PNG exports are written to a private temporary file and only
published after success. Tests cover missing resource roots and unavailable
output directories; a truncated RAW also confirms that the adapter reports a
decode-stage error and its native image-load status without leaving a PNG.

The pinned-source audit found upstream process-global signal handlers and
reachable `exit(1)` paths for allocation, invalid preset data, `ashift`, and
headless database errors. A supervised-worker test uses a private copy of
malformed WB resource data: its child exits with code 1, the parent stays alive,
and two fresh workers then render successfully. A truncated RAW and unwritable
output also exercise recoverable error returns. The final suite records 18
child-process cases and six exact adapter-to-CLI comparisons. These are host containment tests,
not an Android service or IPC implementation. The export API's boolean result
still does not distinguish later pixel-pipeline errors from PNG writer failures.
Step 2c remains partial; do not run the adapter in the Android UI process. It
does not establish GTK-free or Android operation. See
[the adapter notes](../native/host/README.md) for source locations, commands,
evidence, and exact limits.

*Update:* Step 2c was completed afterwards. Masks, multiple instances and
custom module order are now accepted and verified bit-identically; legacy
module versions are still rejected. GTK-free and Android operation followed in
Steps 2d-2f (see [native-engine.md](native-engine.md)).

### Baseline procedure for additional fixtures

1. Record CLI version, executable provenance/hash, operating system, architecture,
   and relevant runtime dependencies. Keep outputs separated by exact desktop
   version; do not compare different releases as if they were the same baseline.
2. Consult the source for the installed release and its `--help` before implementing
   the reference runner. The online development manual may describe newer options.
3. Create isolated configuration, cache, temporary, and database state. Explicitly
   disable OpenCL and user presets/styles; pass the intended XMP explicitly.
   Never let the runner use or migrate the user's normal darktable database.
4. Set and record export format/bit depth, dimensions, output profile and intent,
   resampling, and profile/resource hashes. Prefer a lossless high-bit-depth format
   supported by the pinned build for comparison, rather than JPEG.
5. Export into a new run directory; retain command arguments, exit code, stdout,
   stderr, effective configuration, elapsed time, and output SHA-256 hashes.
6. Repeat under identical settings and compare decoded pixel data. A byte-level
   file difference may be metadata rather than a rendering difference.
7. Recheck input hashes to establish that the originals were unchanged.

Do not invent comparison tolerances in advance. Measure repeatability first, then
define numerical pixel-error thresholds with the same color/output settings for
desktop and ARM. Define separate preview and full-resolution comparisons.

## Fixture expansion

### Step 1d: available 5.6.2 work

The private corpus now includes the original pair and 20 generated history variants.
Sixteen variants enumerate enabled/disabled combinations of exposure, sigmoid,
highlights, and color calibration (`channelmixerrgb`). Four retain the source
history but set `history_end` to 7, 8, 9, or 10. Cached history hashes are removed
from generated variants because they describe the original state.

These are structural XML test mutations, not native-authored edits. The generator
does not decode or change binary parameter blobs and must not be reused as an
application sidecar writer. It leaves the supplied RAW/XMP unchanged, shares the
same hashed RAW, and writes variant sidecars into the ignored local directory.
The native CLI imports each XMP into isolated per-render in-memory library state.

Each variant was exported twice on 5.6.2 at up to 1024 pixels per dimension.
The completed corpus contains 20 paired results and 16 distinct rendered outputs.
All final pairs matched exactly. This demonstrates history-state coverage on one
camera, not 20 independent photos or coverage of masks and module instances.

Commands:

```powershell
.\tools\Expand-DesktopCorpus.ps1 -DarktableCli 'D:\privat\Programming\darktable\bin\darktable-cli.exe'
.\tools\Test-ReferenceGuards.ps1 -DarktableCli 'D:\privat\Programming\darktable\bin\darktable-cli.exe'
.\tools\Test-UnsupportedHistory.ps1 -DarktableCli 'D:\privat\Programming\darktable\bin\darktable-cli.exe'
```

Corpus evidence is under
`compatibility\local\corpora\20261019T111619209Z-047c84765e4c4424bea41b5a1962cdb4`.
Its `fixtures.json` stores generated sidecar hashes and exact mutations.
`results.json` links each case to its render evidence. The tracked inventory
indexes this private corpus; it does not publish the generated sidecars.
Use `-CorpusPath` with that directory to resume an interrupted suite with the same
1024-pixel settings on 5.6.2. Completed evidence is reused; failed cases are rerun
and their earlier evidence remains in the local runs directory.

### Numerical comparison and observed variation

`compatibility/comparison-policy.json` defines exact desktop repeatability:
maximum sample error 0 and changed samples 0. `Compare-ReferencePixels.ps1`
measures maximum absolute error, mean absolute error, RMSE, and changed sample
count in decoded 16-bit RGB, independently of PNG metadata.

An initial `canon-history-05` pair differed in exactly one of 2,104,320 color
samples at 1024 x 685. Its maximum absolute error was 1/65535 (one 16-bit code
value), and RMSE was 0.00068935687084204 code values. The repeated case matched
exactly. This remains a measured nonzero-error observation, not a discarded
failure or proof of a particular cause.

The original differing pair is retained in
`compatibility\local\runs\20261019T111940231Z-c86c2e9fd0d3478692647498872bbac4`.
Use `Compare-ReferencePixels.ps1 -First <png> -Second <png>` to reproduce its
metrics. The default reference runner still fails non-exact repeats; explicit
`-RecordPixelDifferences` observation mode records metrics and warns instead.
Corpus summaries count such non-exact cases rather than labelling them matches.
The comparator was checked against identical pixels and a constructed one-channel,
one-code-value difference.

ARM tolerances were calibrated in Step 2f from measured device renders, separately
for preview and full resolution with identical profiles and settings. They are the
`androidComparison` limits in `compatibility/comparison-policy.json` (mean and RMSE
at most 64, bounded fractions of samples off by more than one or four 8-bit levels)
and are enforced by `tools\Test-AndroidEngine.ps1`.

### Negative behavior

Four reference-runner preflight checks reject a missing sidecar, a hash mismatch,
a required companion the runner cannot support, and a path outside the local
asset directory. Inputs remain unchanged. Evidence:
`compatibility\local\guard-tests\9f8af6058f874af49634fc065326ba76`.
These are harness checks, not proof of native missing-resource validation.

Two synthetic native probes replace the exposure operation with an unknown module
or its parameter version with 999999. **Both exported with CLI exit code 0.**
The unknown-module case logged an ordering diagnostic; neither exit code provided
the strict rejection required by our product contract. Treat their exported images
as unsupported-history observations, never as compatibility successes.
Evidence:
`compatibility\local\negative-history\7da0596219b545249cb9a84121b1f354`.
Step 2's adapter must inspect module/version loading outcomes explicitly and prevent
destructive saves. It must not equate "PNG exists" with "all edits were supported".

### Deferred coverage

Multiple module instances, custom pipeline ordering, and drawn and
drawn+parametric masks are now covered by IMG_7894 and IMG_8136. Still
unavailable: genuine X-Trans and verified LibRaw-path assets, parametric-only
and raster masks, and older-version migration fixtures (see the wanted list in
[test-coverage.md](test-coverage.md)).
Generating synthetic variants does not establish those facts,
and a CR2 extension alone does not verify the sensor or selected decoder.
The 5.6.1 assumption is also untested. ARM numerical gates are defined (see
above); broad compatibility remains open.

The initial inventory includes cases for Bayer, X-Trans, LibRaw decoding, multiple
instances, custom pipeline order, drawn/parametric masks, and legacy migration.
Negative cases must verify explicit rejection and unchanged input hashes.

Each case needs actual assets and an observed expected result; its ID alone is
not evidence. Use at least 20 representative fixtures before claiming broad
compatibility; variants of one RAW alone are insufficient.
Record unsupported cases honestly rather than generating success-shaped exports.

## Later round-trip checks

Import the RAW/XMP in each desktop version being validated, render a version-specific
baseline, open/save in Android, then explicitly reload the updated sidecar in an
isolated desktop library using that same desktop version.
Desktop database history can otherwise hide external XMP changes.

Check both no-op preservation and a deliberate exposure edit. Compare native
history semantics as well as rendered pixels. Add tests for missing resources,
save conflicts, document-provider failures, and interrupted writes before enabling
edits to user-selected originals.
