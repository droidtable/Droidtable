# Snapshot comparison plan

**Status: done 2026-11-24** (implemented P0–P4, owner's check passed; 961 JVM tests green).

## Goal

Add a darktable-style snapshot workflow to Darkroom. A snapshot captures the appearance and the edit state of the current session, so the user can continue editing, compare the current result with a saved-in-session appearance in a split view, and roll the edits back to the captured state.

Snapshots are session-only references. Capturing one is not an XMP history entry, does not modify the sidecar, and does not affect save or export. Existing edits, undo/redo, rendering, and sidecar safety remain authoritative; the rollback only moves the session's edit state, like the history panel does, and publishes nothing until Save XMP.

## Decided behavior (2026-11-24)

- A snapshot button sits in the Darkroom menu bar next to the histogram button, in both the portrait top bar and the landscape side bar. It opens the snapshot menu.
- The menu always contains **Take snapshot**. While snapshots exist, it also lists them, newest first. The menu stays openable while a comparison is active; the menu-bar button shows an active (checked) state while one snapshot is selected.
- Each snapshot row is a **toggle**: tapping the active snapshot deselects it and stops the comparison (normal preview returns); tapping another snapshot switches the comparison to it. To the right of each row is a **down-arrow (download-style, pole + arrowhead + tray)** button that rolls the edit state back to that snapshot.
- Tapping a snapshot row opens the **split comparison**: the snapshot side starts on the **left**, the current preview on the right. **Tapping the divider rotates it 90°** and cycles the snapshot side left → top → right → bottom → left; **dragging** the divider moves it along its axis. The comparison is exited with the **back gesture** or by deselecting the snapshot in the menu (there is no ✕ handle).
- In the split view both images share **one zoom/pan transform**: pinch zoom, drag pan and double-tap stay active and move both sides simultaneously, always aligned.
- **Rollback** (the down-arrow) restores the **full captured state** — the saved XMP history cursor and the pending edits — and **permanently discards** the edits made after the snapshot (they are not redoable). Rollback is also available while comparing; the comparison stays open.
- **Take snapshot** waits for the fresh render of the exact current edit state (no stale captures) and does not change which snapshot is selected.
- **Multiple** snapshots are kept per open photo, capped at 4; taking a fifth replaces the oldest. Snapshots live in memory only and are discarded when the photo/session closes.

## Proposed first release

- Capture the currently displayed edit state (rendered preview plus the session's edit state) as a snapshot from the menu.
- List the session's snapshots in the same menu as toggles; select one to compare, tap it again to deselect.
- Per-snapshot down-arrow button that rolls the edit state back to the snapshot (full state, later edits permanently dropped).
- Compare the current preview with the selected snapshot in a split view: draggable, tappable (rotating) divider, shared simultaneous zoom/pan, back gesture or menu deselect to exit.
- Keep snapshots in memory for the open Darkroom photo only. They are discarded when that photo/session closes; persistence and snapshot management in Lighttable are out of scope.
- Reuse the app's rendered preview. Do not implement darktable's image-processing math in Kotlin and do not create or alter XMP to represent a snapshot.

## Current architecture to build on

`DarkroomViewModel` already owns the edit session and preview state. Preview rendering starts from the session's opened sidecar bytes plus the pending edit list, and the engine's incremental preview path reuses its open image and pixelpipe. `DarkroomScreens` displays the preview and owns the zoom/pan transform. The snapshot feature should fit into that flow rather than add another engine or sidecar pathway.

The menu bars (`DarkroomMenuBar`, `DarkroomSideMenuBar`) and the existing `DropdownMenu` pattern in `DarkroomScreens.kt` host the snapshot button and menu. `EditSession` owns the edit state: `history` (pending edits plus undone ones), `historyIndex`, `selectSavedStep` (saved XMP cursor) and `selectHistoryStep` (pending cursor) are the primitives the rollback builds on; a new `rollbackTo(savedEnd, index)` combines them and clears the undone steps for the permanent discard.

## Implementation plan

### S1 — State model

- Add a pure Kotlin snapshot model (`ui/Snapshot.kt`, no `android.graphics` in the model so it stays JVM-testable): `SnapshotState(id, photoKey, takenAtMillis, savedCursor, historyIndex, historyPrefix, width, height)` — an immutable copy of the edit state at capture — plus `SnapshotSide { LEFT, TOP, RIGHT, BOTTOM }` with its `next()` cycle, and `SnapshotRollback.canRollback(session, snapshot)`, true only while the current history still starts with the captured prefix.
- The ViewModel holds the list of snapshots (`MAX_SNAPSHOTS = 4`, oldest replaced), the owned bitmap copies in a map keyed by id, `comparingId: Long?` (null = no snapshot behavior active), and a `pendingCapture` for the stale-render guard.
- Invalidation and ownership: a snapshot belongs to exactly one photo; changing photos clears the list, recycles the bitmaps and clears `comparingId`; `onCleared` recycles. A failed capture leaves the previous snapshots unchanged.
- Memory policy: one bitmap copy per snapshot at preview resolution (≤ 1024 px, ~4 MB each), accounted and released on removal/photo change/view-model clear.

**Gate:** behavior and ownership are testable without Android or native code.

### S2 — Capture a consistent preview

- **Take snapshot** in the menu; enabled when a ready preview exists, the app is not busy and no modal editor is open.
- Capture the edit state immediately (`session.history`, `historyIndex`, `savedCursor`). If a render for newer edits is still running or queued, fulfill the capture inside `renderLatest()` only when the finished render carried exactly the current edits; never label an older bitmap as the current state.
- Copy the bitmap (`Bitmap.copy(ARGB_8888, false)`) so the next render cannot recycle or replace it. Show a message if capture fails or there is no ready preview.
- Taking a snapshot never changes `comparingId`.

**Gate:** unit tests prove capture uses the latest state, does not mutate edit/history state, and handles render failure and photo changes safely.

### S3 — Menu and comparison presentation

- Add the snapshot button next to the histogram toggle in both menu bars; checked look while `comparingId != null`; the menu is always openable while snapshots exist.
- Menu rows: **Take snapshot**; then one toggle row per snapshot (check indicator on the active one) with the down-arrow rollback button to its right. Tapping the active row deselects (`comparingId = null`), tapping another switches.
- `SplitComparisonView` in `PreviewArea` while comparing: both images drawn into the same destination rect (shared normalized frame, no stretching on dimension changes) with the one shared `ViewTransform`; pinch/drag/double-tap move both sides simultaneously. The divider is **fixed in screen space**: zoom/pan move both images underneath it, the split is evaluated in screen coordinates, and the handle always stays on the visible line, so it can be dragged and tapped at any zoom level. The divider's side starts LEFT and **tap cycles LEFT → TOP → RIGHT → BOTTOM → LEFT** (vertical divider for left/right, horizontal for top/bottom) while **drag moves the fraction** (0..1, clamped); the handle consumes drags so they don't pan. Snapshot clipped to its side, current preview to the other, with side labels; back gesture (or menu deselect) exits.
- Continue rendering current edits while comparison is visible; the snapshot side stays frozen.

**Gate:** UI/model tests cover the toggle semantics, the divider cycle and drag bounds, side clipping, and mode transitions; manually inspect on phone and tablet-sized layouts.

### S4 — Rollback and lifecycle

- New `EditSession.rollbackTo(savedEnd, index)`: `selectSavedStep(savedEnd)` + `selectHistoryStep(index)` + clear the undone steps (permanent discard — later edits are not redoable). The ViewModel validates with `canRollback` first; a diverged history means a message and no change. Rollback is refused while a save is running or a modal editor is open. Then `showPanels` + re-render; the comparison, if open on that snapshot, stays open.
- Clearing/deselecting a snapshot never affects current edits, history cursor, undo/redo, or sidecar save state. Rollback publishes nothing until Save XMP.
- Disable capture while a modal editor is open or the photo is changing; release bitmaps on backgrounding, view-model clearing, and render failure.

**Gate:** lifecycle and interaction tests show no leaked resources, stale-image display, edit mutation, or accidental save/export changes.

### S5 — Tests and verification

- JVM unit tests (`testDebugUnitTest`, per `docs/development.md`) for the snapshot model, `SnapshotSide.next()` cycle, toggle-compare logic, photo scoping, `canRollback` (including branch divergence), and `EditSession.rollbackTo` (saved cursor + prefix restored, rest permanently dropped).
- Compose/UI tests where existing test infrastructure permits; otherwise a repeatable manual checklist.
- Verify the split view with a synthetic image pair that makes sides and divider movement unambiguous; verify both sides zoom together.
- On a physical phone: take two snapshots, edit, compare (zoom/pan, drag and tap the divider through all four sides, back-gesture exit), switch/deselect from the menu, roll back from the menu while comparing, undo/redo, change photos, and confirm the XMP and export contain only normal edit-session state.
- Check memory use with a large preview and ensure cleanup after leaving the photo.

**Exit gate:** users can capture, compare (split view with rotating divider and simultaneous zoom), and roll back to a stable prior state; snapshots never change XMP, undo/redo semantics, or export output on their own.

## Risks and decisions

- **Memory:** each snapshot holds a full preview bitmap (~4 MB at ≤ 1024 px). Capped at 4 snapshots; revisit with a disk-backed cache only if that proves too costly.
- **Stale capture:** previews are asynchronous and edits are coalesced. Tie capture to the exact edit state/render generation and reject stale results.
- **Geometry changes:** crop, rotate, and perspective edits may alter dimensions. Compare in a common normalized frame and test mismatched aspect ratios explicitly.
- **Meaning of "snapshot" (decided 2026-11-24):** a snapshot is a session-only visual reference *plus* an explicit rollback target. Unlike the original draft, rollback deliberately restores the captured edit state (saved cursor + pending edits) and permanently discards later edits; it still never writes XMP by itself.
- **Rollback vs undo/redo:** the rollback drops the undone steps instead of keeping them redoable (decided); the history panel keeps its own undo/redo semantics untouched.
- **Engine work:** expected to require no engine/JNI/Binder changes if the already-rendered preview is sufficient. Revisit only if darktable comparison behavior requires a render mode the current app cannot produce.

## Relevant project references

- `ROADMAP.md`, Step 5: editor scope and open before/after comparison item.
- `app/src/main/kotlin/droidtable/ui/DarkroomViewModel.kt`: preview, edit session, and rendering ownership.
- `app/src/main/kotlin/droidtable/ui/DarkroomScreens.kt`: menu bars (`DarkroomMenuBar`, `DarkroomSideMenuBar`), preview presentation and zoom/pan (`PreviewArea`/`ZoomableImage`), the existing `DropdownMenu` pattern.
- `app/src/main/kotlin/droidtable/ui/PreviewScheduler.kt`: coalesced preview scheduling.
- `app/src/main/kotlin/droidtable/storage/EditSession.kt`: `history`, `historyIndex`, `selectSavedStep`, `selectHistoryStep`; new `rollbackTo`.
- `app/src/main/res/drawable/`: new `ic_snapshot.xml` and down-arrow icon for the menu.
- `docs/development.md`: Kotlin test requirement and test command.
