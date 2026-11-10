// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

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
}
