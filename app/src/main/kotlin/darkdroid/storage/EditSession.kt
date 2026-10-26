// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

enum class EditOutcome {
    APPLIED,

    /** The sidecar has no active, enabled instance with that priority. */
    NO_SUCH_INSTANCE,

    /** The instance's parameter version or size differs from the verified layout. */
    UNSUPPORTED_MODULE_VERSION,

    /** Protocol version 2 saves one edited instance at a time (EngineProtocol.MAX_EDITS). */
    ANOTHER_EDIT_PENDING,

    /** The result would not be a finite value. */
    OUT_OF_RANGE,

    /** The opened sidecar could not be parsed. */
    MALFORMED_SIDECAR,
}

/**
 * The replayable edit list of the UI process (Step 4d decision). The engine keeps no history
 * between requests; every preview or save replays [edit] on top of [opened], so an engine
 * process that dies loses nothing. Edits are relative to the opened sidecar and coalesce per
 * module instance: the latest value wins, and a value equal to the opened one is no edit.
 */
class EditSession(opened: OpenedSidecar) {
    var opened: OpenedSidecar = opened
        private set

    private var target: Target? = null

    private class Target(val field: ModuleLayouts.Field, val priority: Int, val baseline: ModuleInstance, var params: ByteArray)

    /** The edit to apply, or `null` when nothing differs from the opened sidecar (no-op save). */
    val edit: SidecarEdit?
        get() {
            val current = target ?: return null
            if (current.params.contentEquals(current.baseline.params)) return null
            return SidecarEdit(current.field.operation, current.params, current.priority)
        }

    /** The edits to replay: zero or one in protocol version 2. */
    val edits: List<SidecarEdit> get() = listOfNotNull(edit)

    /** Current exposure compensation in EV of instance [priority], or `null` if it cannot be edited. */
    fun exposure(priority: Int = 0): Float? = value(ModuleLayouts.EXPOSURE, priority)

    fun localContrastDetail(priority: Int = 0): Float? = value(ModuleLayouts.LOCAL_CONTRAST_DETAIL, priority)

    fun adjustExposure(deltaEv: Float, priority: Int = 0): EditOutcome =
        adjust(ModuleLayouts.EXPOSURE, priority, deltaEv)

    fun adjustLocalContrastDetail(delta: Float, priority: Int = 0): EditOutcome =
        adjust(ModuleLayouts.LOCAL_CONTRAST_DETAIL, priority, delta)

    /** Drops the pending edit. */
    fun reset() {
        target = null
    }

    /** Continues from the sidecar that a verified save just published; the pending edit is now part of it. */
    fun rebase(published: OpenedSidecar) {
        opened = published
        target = null
    }

    private fun value(field: ModuleLayouts.Field, priority: Int): Float? {
        target?.takeIf { it.field === field && it.priority == priority }?.let { return ModuleLayouts.read(field, it.params) }
        val instance = baseline(field, priority) ?: return null
        return ModuleLayouts.read(field, instance.params)
    }

    private fun baseline(field: ModuleLayouts.Field, priority: Int): ModuleInstance? {
        val instance = try {
            SidecarModules.activeInstance(opened.bytes, field.operation, priority)
        } catch (e: XmpFormatException) {
            null
        } ?: return null
        return instance.takeIf { ModuleLayouts.supports(field, it) }
    }

    private fun adjust(field: ModuleLayouts.Field, priority: Int, delta: Float): EditOutcome {
        require(delta.isFinite()) { "delta must be finite" }
        val pending = target
        if (pending != null && (pending.field !== field || pending.priority != priority) && edit != null) {
            return EditOutcome.ANOTHER_EDIT_PENDING
        }
        val instance = try {
            SidecarModules.activeInstance(opened.bytes, field.operation, priority)
        } catch (e: XmpFormatException) {
            return EditOutcome.MALFORMED_SIDECAR
        } ?: return EditOutcome.NO_SUCH_INSTANCE
        if (!ModuleLayouts.supports(field, instance)) return EditOutcome.UNSUPPORTED_MODULE_VERSION
        val current = pending?.takeIf { it.field === field && it.priority == priority } ?: Target(field, priority, instance, instance.params)
        val next = ModuleLayouts.read(field, current.params) + delta
        if (!next.isFinite()) return EditOutcome.OUT_OF_RANGE
        current.params = ModuleLayouts.write(field, current.params, next)
        target = current
        return EditOutcome.APPLIED
    }
}
