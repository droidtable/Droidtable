// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import android.os.ParcelFileDescriptor;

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
}
