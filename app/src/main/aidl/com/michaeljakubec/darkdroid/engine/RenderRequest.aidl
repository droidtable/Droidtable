// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine;

import android.os.ParcelFileDescriptor;

/**
 * One render of a RAW with an explicit XMP sidecar to a PNG (protocol version 1).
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
    /** Readable. */
    ParcelFileDescriptor raw;
    /** Readable. The XMP sidecar to apply. */
    ParcelFileDescriptor sidecar;
    /** Writable. Receives the PNG. */
    ParcelFileDescriptor output;
    /** Longest edge in pixels; 0 renders at full resolution. */
    int maxDimension;
}
