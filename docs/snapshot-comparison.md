# Snapshot comparison plan

## Goal

Add a darktable-style snapshot workflow to Darkroom. A snapshot captures the appearance of the current edit state so the user can continue editing and compare the current result with that saved-in-session appearance.

Snapshots are temporary comparison references. They are not XMP history entries, do not modify the sidecar, and do not affect save or export. Existing edits, undo/redo, rendering, and sidecar safety remain authoritative.

## Proposed first release

- Let the user capture the currently displayed edit state as a snapshot.
- Let the user compare the current preview with a selected snapshot using a draggable split divider.
- Let the user exit comparison and delete a snapshot.
- Keep snapshots in memory/cache for the open Darkroom photo only. They are discarded when that photo/session closes; persistence and snapshot management in Lighttable are out of scope.
- Support one snapshot first, while keeping the model capable of multiple snapshots if the UI and memory budget allow it.
- Reuse the app's rendered preview. Do not implement darktable's image-processing math in Kotlin and do not create or alter XMP to represent a snapshot.

## Current architecture to build on

`DarkroomViewModel` already owns the edit session and preview state. Preview rendering starts from the session's opened sidecar bytes plus the pending edit list, and the engine's incremental preview path reuses its open image and pixelpipe. `DarkroomScreens` displays the preview and owns the zoom/pan transform. The snapshot feature should fit into that flow rather than add another engine or sidecar pathway.

## Implementation plan

### S1 — Confirm behavior and define the state model

- Inspect darktable 5.6.2's snapshot UI and comparison behavior, including what happens when edits change after capture, how the split divider is controlled, and whether multiple snapshots are selectable.
- Record any intentional Android adaptations. Default proposal: capture the current rendered preview; provide a split comparison with a draggable divider; snapshots are session-only and can be removed.
- Add a pure Kotlin snapshot model containing a stable ID, photo/session identity, captured edit-state identity or immutable edit state, preview dimensions, and owned preview image/cache reference.
- Define invalidation and ownership rules: a snapshot belongs to exactly one photo; changing photos clears it; changing current edits never changes the captured snapshot; a failed capture leaves the previous snapshot unchanged.
- Set a memory policy. Prefer a single snapshot bitmap at preview resolution, account for its allocation, and release it on clear/photo change. If multiple snapshots are implemented, cap their number or use disk-backed cache files with deterministic cleanup.

**Gate:** behavior and ownership are testable without Android or native code.

### S2 — Capture a consistent preview

- Add a Darkroom action such as **Take snapshot** and state for capture progress/results.
- Capture from the preview corresponding to the exact current edit list. If a render is already running or a newer edit is queued, do not label an older bitmap as the current state; wait for or request a render of the latest state.
- Copy or otherwise retain the bitmap independently from the mutable current preview. Do not hold a bitmap that the next render may recycle or replace.
- Associate the snapshot with the current photo identity and preview dimensions. On photo change, cancel any pending capture and release old resources.
- Show a clear message if capture fails or there is no ready preview.

**Gate:** unit tests prove capture uses the latest state, does not mutate edit/history state, and handles render failure and photo changes safely.

### S3 — Add the comparison presentation

- Add a **Compare** action enabled only when a valid snapshot exists.
- Display current and snapshot previews in the existing zoomable image area with a vertical draggable divider; provide a clear visual indication of which side is the snapshot and which is current.
- Keep the existing zoom/pan transform synchronized across both images so corresponding image regions remain aligned. Define how dimension changes (for example crop or orientation edits) map the divider and images; use a shared normalized image frame and avoid stretching either image.
- Provide an accessible way to move the divider and exit comparison. Make controls usable in phone portrait/landscape and large-window layouts.
- Continue rendering current edits while comparison is visible, but keep the captured image frozen. Avoid re-rendering the snapshot for every current edit.

**Gate:** UI/model tests cover divider bounds, side assignment, mode transitions, and dimension/aspect differences; manually inspect on phone and tablet-sized layout.

### S4 — Snapshot lifecycle and edit interactions

- Define behavior for taking a new snapshot while one exists (replace with confirmation or explicit replace action); do not silently accumulate unbounded image memory.
- Allow clearing the snapshot and leaving comparison without affecting current edits, history cursor, undo/redo, or sidecar save state.
- Keep comparison state coherent when undoing/redoing, rewinding history, accepting an editor, saving, or exporting. The current side follows the current preview; the snapshot side stays unchanged until replaced or cleared.
- Disable or safely defer capture/compare during incompatible modal editors or while the photo is changing.
- Ensure app backgrounding, view-model clearing, service death, and render failure release temporary files/bitmaps and restore a usable preview state.

**Gate:** lifecycle and interaction tests show no leaked resources, stale-image display, edit mutation, or accidental save/export changes.

### S5 — Tests and verification

- Add JVM unit tests for snapshot state, photo scoping, replacement/removal, captured-state immutability, and failure cases. Test all new Kotlin logic in the same change, following `docs/development.md`.
- Add Compose/UI tests where existing test infrastructure permits; otherwise document a repeatable manual checklist.
- Verify the compare split with a synthetic image pair that makes left/right orientation and divider movement unambiguous.
- On a physical phone, capture a snapshot, make an edit, compare, move the divider, undo/redo, replace/clear the snapshot, change photos, and confirm the XMP and export contain only normal edit-session state.
- Check memory use with a large preview and ensure cleanup occurs after leaving the photo.

**Exit gate:** users can capture and compare a stable prior preview with the current preview, and snapshots never change XMP, undo/redo semantics, or export output.

## Risks and decisions

- **Memory:** an additional full preview bitmap can be expensive. Start with one snapshot and measure its memory cost; consider a cache file only if bitmap retention is too costly.
- **Stale capture:** previews are asynchronous and edits are coalesced. Tie capture to the exact edit state/render generation and reject stale results.
- **Geometry changes:** crop, rotate, and perspective edits may alter dimensions. Compare in a common normalized frame and test mismatched aspect ratios explicitly.
- **Meaning of “snapshot”:** keep it distinct from saved XMP history. It is a visual reference, not a way to restore edits.
- **Engine work:** expected to require no engine/JNI/Binder changes if the already-rendered preview is sufficient. Revisit only if darktable comparison behavior requires a render mode the current app cannot produce.

## Relevant project references

- `ROADMAP.md`, Step 5: editor scope and open before/after comparison item.
- `app/src/main/kotlin/droidtable/ui/DarkroomViewModel.kt`: preview, edit session, and rendering ownership.
- `app/src/main/kotlin/droidtable/ui/DarkroomScreens.kt`: preview presentation and zoom/pan.
- `app/src/main/kotlin/droidtable/ui/PreviewScheduler.kt`: coalesced preview scheduling.
- `docs/development.md`: Kotlin test requirement and test command.
