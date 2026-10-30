// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import android.os.ParcelFileDescriptor;
import darkdroid.engine.EngineEdit;

/**
 * Applies edits to the opened history and serializes the verified XMP sidecar (protocol version 4).
 * The engine writes the sidecar bytes to [output], a UI-process staging file. It never writes the
 * original sidecar: validating, backing up and publishing are the UI process' job (SidecarStore).
 */
parcelable SidecarRequest {
    int protocolVersion;
    /** 1 to 64 characters of A-Z a-z 0-9 - _; unique per request. */
    String requestId;
    String rawExtension;
    /** Display name of the RAW; the candidate's xmpMM:DerivedFrom is this name (see RenderRequest). */
    String rawName;
    /** Readable. */
    ParcelFileDescriptor raw;
    /**
     * Readable. The opened XMP sidecar, exactly as read by the UI process (for a RAW that has none: the default
     * sidecar this engine created for it). `null` together with no edits asks the engine to create that default
     * sidecar and deliver it into [output].
     */
    ParcelFileDescriptor sidecar;
    /** Writable, empty staging file. Receives the candidate sidecar. */
    ParcelFileDescriptor output;
    /** One edit per changed module instance, at most EngineProtocol.MAX_EDITS; none only for the default-sidecar request. */
    EngineEdit[] edits;
    /**
     * darktable's workflow preference (plugins/darkroom/workflow), one of EngineProtocol.WORKFLOWS. It is set before the
     * RAW is opened and picks the default module order and the auto-applied modules (protocol version 4).
     */
    String workflow;
}