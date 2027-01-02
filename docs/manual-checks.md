# Manual phone checks for modules

Owner checks that are not recorded as passed in `ROADMAP.md` (list of 2026-12-19). Run them on the phone with the
screen on and unlocked. Use a **disposable copy** of a photo and its XMP (never the only copy). Mark each check in
the table at the end and report failures with the step number.

## Common steps (every module)

1. Lighttable: open the photo. Wait for the preview and the status line to finish.
2. Open the Modules panel (menu bar), find the module's card (module group buttons above the cards; the
   "active modules" group shows modules that are on). Expand the card by tapping its name.
3. Switch the module on with its power switch, change a slider, and watch the preview update by itself.
4. Tap a slider's value, type a number outside the soft range but inside the hard range, confirm: the preview follows.
5. Reset the card with its reset icon: the preview returns to the state before the module.
6. Make one more change, then **Save XMP** (or **Create XMP** when there was no sidecar). Expect a success message.
7. Close the photo, reopen it: the edit is still there. Optional: copy the XMP to desktop darktable and compare.

## 1. Exposure: Auto exposure from a region

1. Open a RAW with the exposure card expanded.
2. Tap the pipette next to a slider ("Auto exposure: pick a region").
3. Drag a rectangle over a mid-gray area, tap OK.
4. Expect: the exposure value changes by a plausible amount and the preview brightens or darkens toward middle gray.
5. Repeat on a bright and a dark area; the signs should differ. Cancel (X) once: nothing changes.

## 2. Lens correction

1. Use a RAW from a camera/lens that Lensfun knows (Canon fixtures work), then a JPEG.
2. Switch lens correction on. Expect: camera and lens strings shown read-only; the module is on only when a lens was
   found (a RAW without a lens match stays off).
3. Change the method (embedded metadata / Lensfun database / only manual vignette) and the corrections dropdown;
   corners and distortion visibly change.
4. Change scale, TCA override (red/blue) and the manual vignette sliders; the preview follows.
5. Save, reopen, check the values.

## 3. Vignette

1. Switch the vignette module on, tap **Edit vignette**.
2. Drag the inner and outer ring in a landscape photo, then in a portrait photo: the rings must follow the finger
   without jumping (fixed 2026-11-10).
3. Accept with the check mark; the card sliders show the new scale and fall-off. Cancel once with X.
4. Toggle "Automatic ratio" and repeat step 2.

## 4. Tone equalizer

1. Open the tone equalizer card. Switch it on.
2. Drag the curve nodes / sliders for shadows and highlights; expect a local contrast style change.
3. Tap "Auto adjust: compute from the image's histogram", then check the advanced sliders by tapping values.
4. Save and reload; the curve is restored.

## 5. Sigmoid

1. Use a photo in a sigmoid workflow (Settings > workflow: sigmoid), or add the card to a photo.
2. Change contrast, skew and the color processing options; highlights roll off smoothly, no clipping artifacts.
3. Switch between sigmoid and filmic/AgX in the settings only for photos opened afterwards (an open photo keeps its
   workflow).
4. Save and reload.

## 6. Orientation (flip)

1. Open a photo with the Auto state (the state name is shown below the buttons).
2. Press rotate 90° clockwise, rotate 90° counter-clockwise, flip horizontally, flip vertically in different
   sequences: 4x rotate returns to the start; clockwise then counter-clockwise returns to the start.
3. Press the combination rotate+flip and check the state name changes to the expected name (e.g. "Transpose").
4. Save with an explicit state (not Auto), reload: the same orientation is kept. Press Auto: the photo's own
   orientation returns.
5. On a CR3 or RAF the buttons stay disabled while Auto (known limit).

## 7. Perspective editor

1. Open "Rotate and perspective", expand "Manual perspective" and change the lens shift and shear sliders.
2. Tap a structure button, draw lines on a building edge, tap a fit button (vertical, horizontal, both).
3. Use the automatic structure on a large photo and note how long it takes; accept with the check mark.
4. Check that the preview and the crop (automatic cropping dropdown) follow; save and reload.

## 8. Local contrast and sharpen

1. Open both cards; change every slider and the local contrast mode dropdown.
2. Compare the same photo and the same values in desktop darktable (same XMP): the look should match.

## 9. White balance, color calibration, color balance rgb

1. White balance: change temperature/tint; note that with the color calibration CAT active the white balance
   coefficients are read-only and the adaptation "none" unlocks them.
2. Color calibration: visit all tabs, change illuminant and adaptation; no crash, preview follows.
3. Color balance rgb: master, 4 ways and masks tabs; type a hue shift beyond the soft range; save and reload.

## 17. Always-on RAW module cards (rawprepare, demosaic, colorin, colorout)

Roadmap Step 5 open item (engine dd.56+; the debug app now carries dd.57, installed 2026-12-31). Run on a CR2
(IMG_8136.CR2 or IMG_7894.CR2 in Documents/Droidtable) and on a CR3 (Canon_EOS_R6_RAW.CR3 in
Documents/DroidtableLabels; or adb-push a copy into the current folder). Work on disposable copies: the saves below
overwrite the phone's sidecar (restore with adb push from `compatibility/local/inputs/`). Phone screen on and
unlocked. Sliders are scrollers: drag to change, tap the value to type a number, double-tap to reset.

1. Lighttable: tap the photo, wait for the preview and the status line to finish. Open the Modules panel.
2. Tap the "active modules" group icon (the first icon of the group row). Expect exactly the four cards
   "Raw black/white point", "Demosaic", "Input color profile", "Output color profile" — with NO power switch
   (they are always on). Screenshot the panel.
3. Raw black/white point: expand the card. On a color Bayer CR2/CR3 expect four "Black level" sliders plus
   "White point"; "Flat field correction" only when the engine reports a GainMap. Drag Black level 0 (preview
   re-renders), tap its value and type 512, confirm; double-tap to reset to the opened value.
4. Demosaic: expand. "Method" lists only the sensor's methods (Bayer: PPG, AMaZE, VNG4, RCD, LMMSE, dual variants,
   VNG...; no X-Trans entries). Switch RCD -> AMaZE and back; method-specific rows show/hide like desktop (Edge
   threshold only for PPG, Dual threshold for dual, LMMSE refine for LMMSE). Expand the collapsed
   "capture sharpen controls", switch "Capture sharpen" on, move Radius (0 = auto, note shown), Contrast
   sensitivity, Corner boost, Sharp center, Iterations; preview follows. Double-tap one to reset.
5. Input color profile: expand. "Input profile" lists the image-specific entries first (embedded ICC/matrix,
   standard/enhanced/vendor/alternate color matrix — as the engine reports), then the built-ins; "Working
   profile"; "Gamut clipping". Pick "standard color matrix" (file-name field clears like desktop), then working
   profile "linear Rec709 RGB", gamut clipping "sRGB"; preview follows.
6. Output color profile: expand. "Export profile" (default sRGB) with the note that the darkroom shows the
   display profile and this one applies to exports. Set it to "Adobe RGB (compatible)" for step 8.
7. Save: tap the save icon in the Darkroom top bar ("Save XMP"; "Create XMP" if no sidecar) — expect a success
   message. Pull the sidecar (`adb pull /sdcard/Documents/<folder>/<photo>.xmp`) and check it gained the four
   module items with your values; on desktop, darktable-cli renders it. Close the photo, reopen: the cards show
   the saved values.
8. Export with Adobe RGB: Lighttable, long-press the photo > "Export…"; Format JPEG, Export (the dialog has no
   profile picker — the export uses the "Export profile" set on the Output color profile card in step 6, here Adobe
   RGB (compatible); output goes to `<folder>/darktable_exported/`). Expect success; the output file exists and opens
   (on desktop its embedded profile is Adobe RGB). Set the export profile of the photo back to sRGB and save again.
9. Repeat steps 1-7 briefly on the CR3: same four cards under "active modules", Bayer method list, thumbnail
   from the embedded preview, one edit saves and reloads.
10. Evidence: screenshots of each expanded card, the saved XMPs, the export file, and "no FATAL EXCEPTION" in
    `adb logcat -d`. Mark row 17 in the table below.

## Beyond modules

- Mask M4 (parametric): add a mask to a card, open the parametric section, move the channel ramps, combine with a
  drawn mask, save, reload.
- "Open with": from a file manager open a RAW with Droidtable; the sidecar should be used when its folder is granted.
- Backlight check and display color-shift warning (Settings and Lighttable banner with Night Light on).
- Duplicate manager: long-press a photo, duplicate image / original, edit each independently.
- Export: long-press > Export, each format once; check the output file opens.
- Leaving with unsaved edits (D1): make an edit, press back; a dialog offers Save, Discard, Cancel. Save leaves
  and keeps the edit, Discard loses it, Cancel stays. Without edits back leaves at once. If a save fails the
  photo stays open.
- Diagnostics (B4): Settings > Share diagnostics opens the share sheet with a text file. Save it or mail it to
  yourself; it should show the app, engine and Android versions, the memory and a log, with no photo names or paths.
- Background export (planned): start a full export, switch to another app, turn the screen off for a minute, come back.

## Results

| # | Check | Date | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Auto exposure | 2026-12-19 | PASS | all steps passed (owner) |
| 2 | Lens correction | 2026-12-21 | PASS | owner |
| 3 | Vignette | 2026-12-21 | PASS | owner |
| 4 | Tone equalizer | 2026-12-21 | PASS | owner |
| 5 | Sigmoid | 2026-12-21 | PASS | owner |
| 6 | Orientation | 2026-12-21 | PASS | owner |
| 7 | Perspective editor | 2026-12-21 | PASS | owner |
| 8 | Local contrast, sharpen | 2026-12-21 | PASS | owner |
| 9 | WB, calibration, color balance rgb | 2026-12-21 | PASS | owner, parts A-C |
| 10 | Mask M4 (parametric) | 2026-12-21 | PASS | owner |
| 11 | "Open with" | 2026-12-21 | NOT READY | owner; not a blocker for 0.1; improvement tracked as issue #19 (enhancement, 2027-01-02) |
| 12 | Backlight and color-shift warning | 2026-12-21 | PASS (limit) | owner: backlight and Night Light banner pass; Bedtime grayscale is not detectable by a normal app (system-only saturation), accepted for 0.1 |
| 13 | Duplicates | 2026-12-21 | PASS | owner |
| 14 | Export | 2026-12-21 | PASS | owner |
| 15 | Background export | 2026-12-21 | PASS | owner; 1 min and 3 min screen-off cases |
| 17 | Always-on RAW module cards (rawprepare, demosaic, colorin, colorout) on CR2 + CR3, incl. Adobe RGB export | 2026-12-31 | PASS (automated) | ran automatically on the phone (Fairphone 6, debug app + dd.57): 29 PASS / 0 FAIL, no crash; evidence `compatibility/local/android-rawmodules/20261231T182229866Z`; section 17 above |
| 18 | Leaving with unsaved edits (D1): Save / Discard / Cancel | 2027-01-02 | PASS | owner |
| 19 | Share diagnostics (B4) | 2027-01-02 | PASS | owner |
