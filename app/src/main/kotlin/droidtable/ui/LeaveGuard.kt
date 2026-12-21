// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

/**
 * Holds an action that would leave the open photo (back button, opening another photo) while it has unsaved edits,
 * until the user chose between saving, discarding and staying. Pure logic; the dialog and the save live in the
 * ViewModel and the UI.
 */
class LeaveGuard(private val hasUnsavedEdits: () -> Boolean) {
    private var pending: (() -> Unit)? = null

    /** True while an action waits for the user's choice. */
    val waiting: Boolean get() = pending != null

    /** Runs [action] right away when nothing would be lost; otherwise holds it and returns false. */
    fun leave(action: () -> Unit): Boolean {
        if (!hasUnsavedEdits()) {
            pending = null
            action()
            return true
        }
        pending = action
        return false
    }

    /** The user chose to discard: runs the held action. */
    fun discard() {
        val action = pending ?: return
        pending = null
        action()
    }

    /** The user chose to stay: drops the held action. */
    fun cancel() {
        pending = null
    }

    /** The user chose to save: hands the held action to the caller, which runs it once the save succeeded. */
    fun takePending(): (() -> Unit)? {
        val action = pending
        pending = null
        return action
    }
}
