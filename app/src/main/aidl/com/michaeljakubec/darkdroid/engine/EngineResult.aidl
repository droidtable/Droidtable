// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine;

/** Result of a request (protocol version 1). See EngineOutcome for the outcome values. */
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
}
