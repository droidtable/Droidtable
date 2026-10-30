// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import android.os.ParcelFileDescriptor;
import darkdroid.engine.EngineEdit;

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
     * darktable's workflow preference (plugins/darkroom/workflow), one of EngineProtocol.WORKFLOWS. It is set before the
     * RAW is opened and picks the default module order and the auto-applied modules (protocol version 4).
     */
    String workflow;
}
