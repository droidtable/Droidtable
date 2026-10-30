// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import android.os.ParcelFileDescriptor;

/**
 * Exports a RAW with its sidecar as darktable's export module with the disk storage would (protocol version 4).
 * The engine writes the file to [output], a UI-process staging file, and returns the file name the pattern expands
 * to (EngineResult.outputName). Placing it next to the RAW and handling an existing file is the UI process' job.
 * See ExportOptions in NativeEngine.kt for the meaning of the option fields.
 */
parcelable ExportRequest {
    int protocolVersion;
    /** 1 to 64 characters of A-Z a-z 0-9 - _; unique per request. */
    String requestId;
    String rawExtension;
    /** Display name of the RAW; the pattern's variables ($(FILE_NAME), ...) are taken from it. */
    String rawName;
    /** Readable. */
    ParcelFileDescriptor raw;
    /** Readable. The sidecar to export; `null` exports the default history of a fresh import. */
    ParcelFileDescriptor sidecar;
    /** Writable, empty staging file. Receives the exported file. */
    ParcelFileDescriptor output;
    /** darktable format module name: jpeg, png, tiff, pdf, ppm or pfm. */
    String format;
    /** Format settings: keys below plugins/imageio/format/<format>/ and their values, pairwise. */
    String[] settingKeys;
    String[] settingValues;
    int maxWidth;
    int maxHeight;
    boolean isScaling;
    double scaleFactor;
    boolean upscale;
    boolean highQuality;
    int iccType;
    int iccIntent;
    /** darktable's file name pattern, without extension, for example $(FILE_FOLDER)/darktable_exported/$(FILE_NAME). */
    String pattern;
    /**
     * darktable's workflow preference (plugins/darkroom/workflow), one of EngineProtocol.WORKFLOWS. It is set before the
     * RAW is opened and picks the default module order and the auto-applied modules (protocol version 4).
     */
    String workflow;
}
