// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import android.os.ParcelFileDescriptor;
import darkdroid.engine.EngineEdit;

/**
 * One render of a RAW with an explicit XMP sidecar to a PNG (protocol version 2).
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
}
