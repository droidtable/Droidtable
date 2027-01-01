// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine;

import android.os.ParcelFileDescriptor;
import droidtable.engine.EngineEdit;

/**
 * One render of a RAW with an explicit XMP sidecar to a PNG (protocol version 4).
 * The caller opens the files (for example from Storage Access Framework URIs) and passes the
 * descriptors; the engine process never needs the caller's URI permissions and never writes
 * to the original files.
 */
parcelable RenderRequest {
    int protocolVersion;
    /** 1 to 64 characters of A-Z a-z 0-9 - _; unique per request. */
    String requestId;
    /** File name extension of the RAW (1 to 8 letters or digits); decoders select by it. */
    String rawExtension;
    /** Display name of the RAW; the engine stages the RAW under it so that darktable writes the real xmpMM:DerivedFrom. */
    String rawName;
    /** Readable. */
    ParcelFileDescriptor raw;
    /** Readable. The XMP sidecar to apply. `null` renders the default history of a fresh import. */
    ParcelFileDescriptor sidecar;
    /** Writable. Receives the PNG. */
    ParcelFileDescriptor output;
    /** Longest edge in pixels; 0 renders at full resolution. */
    int maxDimension;
    /** Edits applied to the opened history before rendering; empty renders the sidecar as is. */
    EngineEdit[] edits;
    /**
     * Empty: a one-shot high-quality render. Otherwise an interactive preview session of this image (for example its
     * RAW URI): the engine keeps the image open while the key and the sidecar bytes stay the same, applies only the
     * edits that changed, and renders the faster preview (dd_host_render_preview) that reuses unchanged modules.
     */
    String sessionKey;
    /**
     * Protocol 10, preview renders only (non-empty sessionKey): render the mask of this module instance
     * (dd_host_render_mask) as the preview PNG instead of the image — darktable's own "show mask" output,
     * drawn forms + parametric blendif + mask blur/feathering. The edits are applied first, so the mask
     * matches the preview rendered with the same edits. Empty string: a normal preview.
     */
    String maskOperation;
    /** Protocol 10: the instance priority (multi_priority) of [maskOperation]; required when it is non-empty. */
    int maskPriority;
    /**
     * Protocol 15: with maskOperation `filmicrgb`, render filmic rgb's highlight reconstruction mask of that instance
     * (dd_host_render_filmic_mask, desktop's "display highlight reconstruction mask") instead of its blend mask.
     */
    boolean highlightMask;
    /**
     * Protocol 16: with non-empty maskOperation, the dt_dev_pixelpipe_display_mask_t bits for dd_host_render_mask's
     * request_mask_display instead of the default DISPLAY_MASK — e.g. DISPLAY_CHANNEL|channel (blend_gui.c's 'c' over
     * a blendif slider) renders that channel in false color via gamma.c; DISPLAY_OUTPUT marks the out slider.
     * 0: the "show mask" render, since protocol 17 the mask itself as gray (the app tints it yellow).
     */
    int maskDisplay;
    /**
     * darktable's workflow preference (plugins/darkroom/workflow), one of EngineProtocol.WORKFLOWS. It is set before the
     * RAW is opened and picks the default module order and the auto-applied modules (protocol version 4).
     */
    String workflow;
    /**
     * Protocol 18: the module in focus for this preview render, desktop's dev->gui_module (dd_host_set_focus): the
     * later modules its operation_tags_filter() hides are skipped, e.g. retouch hides crop and framing so the whole
     * image can be retouched. Empty: no module in focus.
     */
    String focusOperation;
    /** Protocol 18: the instance priority (multi_priority) of focusOperation. */
    int focusPriority;
    /**
     * Protocol 19: the zoomed view (dd_host_render_region): null for a whole-image preview; otherwise the visible
     * rectangle (x0, y0, x1, y1) as fractions of the preview of maxDimension. The PNG is then only that rectangle,
     * rendered regionWidth pixels wide but never above 1:1, and EngineResult.regionRect says which part it is.
     */
    float[] regionRect;
    /** Protocol 19: the output width the zoomed rectangle is rendered at (1..EngineProtocol.MAX_REGION_SIDE). */
    int regionWidth;
    /**
     * Protocol 20: with maskOperation `retouch`, render that instance's "display wavelet scale" (desktop's retouch
     * button, dd_host_render_retouch_scale) instead of a mask: 1 with its preview levels, 2 with desktop's auto levels;
     * EngineResult.retouchLevels returns the levels used. 0: no scale display.
     */
    int retouchScale;
    /**
     * Protocol 22 (issue #5): instead of a render, deliver the image file's own preview as darktable's lighttable takes
     * it for an unaltered image (dd_host_embedded_preview: exiv2's largest embedded JPEG, also for CR3 and other
     * non-TIFF containers). The output receives the JPEG as it is; EngineResult.autoValue carries the EXIF orientation
     * (1..8, 0 = no tag). No image is opened and an open preview session is kept; sidecar, edits and the render fields
     * are ignored.
     */
    boolean embeddedPreview;
    /**
     * Protocol 25: instead of a render, write the input of the ashift instance ashiftPriority as desktop's preview pipe
     * feeds it to "get structure" (dd_host_ashift_input): a "DDAI" header (magic, version, width, height as u32) and
     * width*height RGBA floats. EngineResult.ashiftInput returns width, height, x/y offset and scale.
     */
    boolean ashiftInput;
    /** Protocol 25: the ashift instance (multi_priority) of ashiftInput. */
    int ashiftPriority;
}
