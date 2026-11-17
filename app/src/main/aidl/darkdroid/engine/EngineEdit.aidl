// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

/**
 * One module edit (protocol version 3): the complete native parameter blob of one module
 * instance at the module version of the pinned engine. Opaque to the contract; the UI process
 * builds it from the sidecar it opened and the engine appends it as an undoable history item.
 */
parcelable EngineEdit {
    /** A module operation such as `exposure` or `channelmixerrgb`; see EngineProtocol.EDITABLE_OPERATIONS. */
    String operation;
    /** multi_priority of the edited instance; the instance must exist in the active history. */
    int priority;
    byte[] params;
    /** The enabled state of the instance after the edit; switching a module on or off is an edit. */
    boolean enabled = true;
    /** The instance label (multi_name) after the edit; null leaves it unchanged, empty clears it. */
    String name;
    /** Protocol 8: the new blend params (420 bytes, develop blend version 14); null preserves the opened blend state. */
    byte[] blend;
    /** Protocol 8: the complete drawn mask form list as a TLV blob (Masks.encodeForms); null leaves drawn forms unchanged. */
    byte[] masks;
}