// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine;

/** Result of a request (protocol version 3). See EngineOutcome for the outcome values. */
parcelable EngineResult {
    int protocolVersion;
    String requestId;
    String outcome;
    /** dd_status of the native call, 0 when no native call failed. */
    int status;
    /** dd_stage of the failure. */
    int stage;
    /** Decoder or other native detail code. */
    int nativeCode;
    /** Human-readable, actionable; for logs and error dialogs, not for parsing. */
    String message;
    /** Export only: the expanded file name relative to the RAW's folder, '/'-separated, with extension. */
    String outputName;
    /** Session info only: whether a lens correction source (embedded metadata or a Lensfun database match) was found. */
    boolean lensFound;
    /** Session info only: the lens module's default params for the open image (dd_host_lens_defaults), empty when not found. */
    byte[] lensParams;
    /**
     * Session info only: the region-based auto value for the requested pick box and pick target
     * (dd_host_exposure_auto / dd_host_color_balance_auto), NaN when not requested.
     */
    double autoValue;
    /**
     * Session info only (protocol 9): the drawn-mask geometry for InfoRequest.maskGeometryGrid, null when not
     * requested. Layout of dd_host_mask_geometry (droidtable_host.h): input w, h, preview w, h, then the forward
     * (input -> preview fractions) and backward grids.
     */
    float[] maskGeometry;
    /**
     * Protocol 11: the open image's blending-capable module operations, comma-separated
     * (dd_host_blending_operations, IOP_FLAGS_SUPPORTS_BLENDING) — exactly the modules darktable
     * shows a mask button for. Null when the engine did not report them.
     */
    String blendingOperations;
    /** Protocol 15: the default params of InfoRequest.defaultsOperation; null when not requested. */
    byte[] moduleDefaults;
    /**
     * Protocol 15: pick target `pickStats` (dd_host_pick_stats): mean R, G, B, min R, G, B, max R, G, B and the mean's
     * work-profile luminance of the box at the module's input; null when not requested.
     */
    float[] pickStats;
    /**
     * Protocol 18: with InfoRequest.focusOperation and maskGeometryGrid, the border of the normal (unfocused) preview
     * inside the focused one (dd_host_focus_frame): 4 x 16 points clockwise from the top left, (x, y) fractions of
     * the focused preview — desktop's crop frame drawn over the whole image. Null when not requested.
     */
    float[] focusFrame;
    /**
     * Protocol 19: with RenderRequest.regionRect, the rectangle the PNG actually shows (x0, y0, x1, y1 fractions of
     * the preview; whole output pixels, so slightly larger than asked), then the width and height of the preview those
     * fractions refer to (an edit such as crop changes it). Null otherwise.
     */
    float[] regionRect;
    /** Protocol 20: with RenderRequest.retouchScale, the three preview levels the scale was shown with. Null otherwise. */
    float[] retouchLevels;
    /**
     * Protocol 20: after a normal preview render, the processed image's full-resolution width and height (its 1:1
     * size, dd_host_preview_full_size); the zoom limit (desktop's 1600 %) and double-tap 100 % use it. Null otherwise.
     */
    float[] fullSize;
    /**
     * Protocol 23: with InfoRequest.imageOptions, dd_host_image_options' "key=value" lines (sensor type, monochrome,
     * sRaw, gain maps, colorin's image profiles, ...). Null otherwise.
     */
    String imageOptions;
    /** Protocol 25: with RenderRequest.ashiftInput, the buffer's width, height, x/y offset and scale. Null otherwise. */
    float[] ashiftInput;
    /** Protocol 25: with InfoRequest.ashiftPoints, the instance's input width and height, then the mapped pairs. */
    float[] ashiftPoints;
}
