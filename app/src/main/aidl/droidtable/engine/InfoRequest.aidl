// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine;

import android.os.ParcelFileDescriptor;
import droidtable.engine.EngineEdit;

/**
 * Session information request (protocol version 6), no output file: the engine answers from its open
 * preview session (same session semantics as RenderRequest.sessionKey). Without a pick box this carries
 * the lens correction defaults of the open image (dd_host_lens_defaults: EXIF plus the Lensfun database
 * search), delivered as EngineResult.lensFound / EngineResult.lensParams. With a pick box it asks for
 * a region-based auto computation (see pickTarget), delivered as EngineResult.autoValue.
 */
parcelable InfoRequest {
    int protocolVersion;
    /** 1 to 64 characters of A-Z a-z 0-9 - _; unique per request. */
    String requestId;
    /** File name extension of the RAW (1 to 8 letters or digits); decoders select by it. */
    String rawExtension;
    /** Display name of the RAW; the engine stages the RAW under it so that darktable writes the real xmpMM:DerivedFrom. */
    String rawName;
    /** Readable. */
    ParcelFileDescriptor raw;
    /** Readable. The XMP sidecar in use. `null` opens the default history of a fresh import. */
    ParcelFileDescriptor sidecar;
    /**
     * Non-empty: the interactive preview session of this image (for example its RAW URI): the engine keeps
     * the image open while the key and the sidecar bytes stay the same.
     */
    String sessionKey;
    /** darktable's workflow preference (plugins/darkroom/workflow), one of EngineProtocol.WORKFLOWS. */
    String workflow;
    /**
     * Session info variant: when non-null, a region-based auto computation instead of lens defaults — the
     * pick rectangle in normalized coordinates of the displayed preview (x0, y0, x1, y1 in 0..1).
     */
    double[] pickBox;
    /**
     * The parameter the pick box is measured for (required when pickBox is non-null): "exposure" for the
     * exposure EV (dd_host_exposure_auto), "cbWhiteFulcrum" / "cbGrayFulcrum" for the color balance rgb
     * mask fulcrums (dd_host_color_balance_auto).
     */
    String pickTarget;
    /** Target lightness L for the exposure-auto pick (50 is middle grey). */
    double targetLightness;
    /**
     * Protocol 9: > 0 asks for the drawn-mask geometry of the preview (dd_host_mask_geometry) with this grid size
     * (EngineProtocol.MASK_GEOMETRY_GRIDS), delivered as EngineResult.maskGeometry. The edits are applied to the
     * session first, exactly like a preview render with the same edits, so the geometry matches that preview.
     */
    int maskGeometryGrid;
    /** Protocol 9: the pending edits for maskGeometryGrid (same rules as RenderRequest.edits); null = none. */
    EngineEdit[] edits;
    /**
     * Protocol 12: non-empty with maskGeometryGrid > 0 asks for the geometry in this module instance's own frame
     * (dd_host_module_geometry: its buffer size, mapped only through the distorting modules after it) instead of the
     * pipe input; e.g. graduatednd's line. Same EngineResult.maskGeometry layout.
     */
    String geometryOperation;
    /** Protocol 12: the instance priority (multi_priority) of geometryOperation. */
    int geometryPriority;
    /** Protocol 14: the instance priority (multi_priority) the AgX pick targets sample (dd_host_agx_pick). */
    int pickPriority;
    /** Protocol 15: the module whose input pickTarget `pickStats` measures (dd_host_pick_stats), at pickPriority. */
    String pickOperation;
    /**
     * Protocol 15: non-empty asks for this module's default params for the open image (dd_host_module_defaults, its
     * reload_defaults with the EXIF and workflow), delivered as EngineResult.moduleDefaults.
     */
    String defaultsOperation;
    /**
     * Protocol 21: the instance the defaults are for: 0 the first instance's, a higher multi_priority those desktop's
     * "new instance" gets (exposure's +0.7 EV and compensations belong to the first instance only).
     */
    int defaultsPriority;
    /**
     * Protocol 18: the module in focus (see RenderRequest.focusOperation) for the maskGeometryGrid answer: the
     * geometry then maps into the focused preview, and EngineResult.focusFrame carries the normal preview's border
     * in it (dd_host_focus_frame). Empty: no module in focus.
     */
    String focusOperation;
    /** Protocol 18: the instance priority (multi_priority) of focusOperation. */
    int focusPriority;
    /**
     * Protocol 23: true asks what the GUIs of the always-on RAW modules show for the open image
     * (dd_host_image_options), delivered as EngineResult.imageOptions.
     */
    boolean imageOptions;
    /**
     * Protocol 25: (x, y) pairs mapped by dd_host_ashift_points for the ashift instance ashiftPriority: ashiftDirection 0
     * from fractions of its input to its params' saved-line space, 1 back; delivered as EngineResult.ashiftPoints.
     */
    float[] ashiftPoints;
    int ashiftDirection;
    int ashiftPriority;
}
