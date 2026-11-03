// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol

enum class EditOutcome {
    APPLIED,

    /** The module has no enabled instance with that priority and cannot be added (see [EditSession]). */
    NO_SUCH_INSTANCE,

    /** The instance's parameter version or size differs from the verified layout. */
    UNSUPPORTED_MODULE_VERSION,

    /** More modules would be changed than one save can carry (EngineProtocol.MAX_EDITS). */
    TOO_MANY_EDITS,

    /** The result would not be a finite value. */
    OUT_OF_RANGE,

    /** The opened sidecar could not be parsed. */
    MALFORMED_SIDECAR,
}

/**
 * The replayable edit list of the UI process (Step 4d decision). The engine keeps no history
 * between requests; every preview and save replays [edits] on top of [opened], so an engine
 * process that dies loses nothing. Edits are relative to the opened sidecar and coalesce per
 * module instance: the latest value wins, and params equal to the opened ones are no edit.
 *
 * A module that the opened history does not contain (sharpen or local contrast on a default history) is edited
 * from its documented default params; its first edit switches it on, and returning to the defaults removes the edit.
 * Only the base instance (priority 0) of a standard module order can be added, like in the engine.
 * [raw] selects the defaults: a non-raw image (JPEG, ...) can also add exposure, white balance and color calibration,
 * whose RAW defaults depend on the camera (see [ModuleLayouts.defaultParams]).
 */
class EditSession(opened: OpenedSidecar, val raw: Boolean = true) {
    var opened: OpenedSidecar = opened
        private set

    private class Target(
        val operation: String,
        val priority: Int,
        val baseline: ByteArray,
        val baselineEnabled: Boolean,
        var params: ByteArray,
        /** The switch the user set; `null` follows the parameters: changed params switch a module on, like in darktable. */
        var explicit: Boolean? = null,
        /** `false` for a module the opened history lacks: it can only be switched on, so "off" is no edit. */
        val inHistory: Boolean = true,
    ) {
        val enabled: Boolean get() = explicit ?: (!params.contentEquals(baseline) || baselineEnabled)

        fun toEdit(): SidecarEdit? =
            if ((params.contentEquals(baseline) && enabled == baselineEnabled) || (!inHistory && !enabled)) null
            else SidecarEdit(operation, params, priority, enabled)
    }

    private val targets = LinkedHashMap<Pair<String, Int>, Target>()

    /** The edits to replay, in the order the modules were first changed. At most [EngineProtocol.MAX_EDITS]. */
    val edits: List<SidecarEdit> get() = targets.values.mapNotNull { it.toEdit() }

    /** The single edit, for callers that save one module at a time; `null` when there is none or several. */
    val edit: SidecarEdit? get() = edits.singleOrNull()

    /** Current value of [field] in instance [priority], or `null` if the module cannot be edited. */
    fun value(field: ModuleLayouts.Field, priority: Int = 0): Float? {
        targets[field.operation to priority]?.let { return ModuleLayouts.read(field, it.params) }
        return resolve(field, priority).let { (it as? Resolved.Found)?.target?.let { t -> ModuleLayouts.read(field, t.params) } }
    }

    /** Sets [field] to [value] (absolute). */
    fun set(field: ModuleLayouts.Field, value: Float, priority: Int = 0): EditOutcome {
        require(value.isFinite()) { "value must be finite" }
        val key = field.operation to priority
        val existing = targets[key]
        val target = existing ?: when (val r = resolve(field, priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        val changed = ModuleLayouts.write(field, target.params, value)
        val explicit = if (changed.contentEquals(target.params) || target.explicit == true) target.explicit else null
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, changed, explicit, target.inHistory)
        if (!exceedsLimit(target, probe)) {
            target.params = changed
            target.explicit = explicit
            targets[key] = target
            return EditOutcome.APPLIED
        }
        return EditOutcome.TOO_MANY_EDITS
    }

    /** Whether replacing [current] by [next] would make one more module an edit than a save can carry. */
    private fun exceedsLimit(current: Target, next: Target) =
        current.toEdit() == null && next.toEdit() != null && edits.size >= EngineProtocol.MAX_EDITS

    /** Whether the instance is switched on in the pending state, or `null` if the module cannot be edited. */
    fun enabled(operation: String, priority: Int = 0): Boolean? {
        targets[operation to priority]?.let { return it.enabled }
        return (resolve(representative(operation), priority) as? Resolved.Found)?.target?.enabled
    }

    /** Switches a module instance on or off. A module that is not in the history can only be switched on. */
    fun setEnabled(operation: String, on: Boolean, priority: Int = 0): EditOutcome {
        val key = operation to priority
        val existing = targets[key]
        val target = existing ?: when (val r = resolve(representative(operation), priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, target.params, on, target.inHistory)
        if (exceedsLimit(target, probe)) return EditOutcome.TOO_MANY_EDITS
        target.explicit = on
        targets[key] = target
        return EditOutcome.APPLIED
    }

    private fun representative(operation: String) =
        ModuleLayouts.ALL.firstOrNull { it.operation == operation } ?: throw IllegalArgumentException("unknown module $operation")

    fun adjust(field: ModuleLayouts.Field, delta: Float, priority: Int = 0): EditOutcome {
        require(delta.isFinite()) { "delta must be finite" }
        val current = value(field, priority) ?: return resolveFailure(field, priority)
        val next = current + delta
        if (!next.isFinite()) return EditOutcome.OUT_OF_RANGE
        return set(field, next, priority)
    }

    fun exposure(priority: Int = 0): Float? = value(ModuleLayouts.EXPOSURE, priority)

    fun localContrastDetail(priority: Int = 0): Float? = value(ModuleLayouts.LOCAL_CONTRAST_DETAIL, priority)

    fun adjustExposure(deltaEv: Float, priority: Int = 0): EditOutcome = adjust(ModuleLayouts.EXPOSURE, deltaEv, priority)

    fun adjustLocalContrastDetail(delta: Float, priority: Int = 0): EditOutcome =
        adjust(ModuleLayouts.LOCAL_CONTRAST_DETAIL, delta, priority)

    /** Whether [field] can be edited in this sidecar at all (the darkroom disables controls that cannot). */
    fun canEdit(field: ModuleLayouts.Field, priority: Int = 0): Boolean =
        targets.containsKey(field.operation to priority) || resolve(field, priority) is Resolved.Found

    /** Drops the pending edit of one module instance (its sliders return to the opened values). */
    fun discard(operation: String, priority: Int = 0) {
        targets.remove(operation to priority)
    }

    /** Drops all pending edits. */
    fun reset() {
        targets.clear()
    }

    /** Continues from the sidecar that a verified save just published; the pending edits are now part of it. */
    fun rebase(published: OpenedSidecar) {
        opened = published
        targets.clear()
    }

    private sealed class Resolved {
        class Found(val target: Target) : Resolved()
        class Failed(val outcome: EditOutcome) : Resolved()
    }

    private fun resolveFailure(field: ModuleLayouts.Field, priority: Int): EditOutcome =
        (resolve(field, priority) as? Resolved.Failed)?.outcome ?: EditOutcome.NO_SUCH_INSTANCE

    private fun resolve(field: ModuleLayouts.Field, priority: Int): Resolved {
        val state = try {
            SidecarModules.instanceState(opened.bytes, field.operation, priority)
        } catch (e: XmpFormatException) {
            return Resolved.Failed(EditOutcome.MALFORMED_SIDECAR)
        }
        return when (state) {
            is InstanceState.Active -> found(field, priority, state.instance, true)
            is InstanceState.Disabled ->
                state.instance?.let { found(field, priority, it, false) } ?: Resolved.Failed(EditOutcome.NO_SUCH_INSTANCE)
            InstanceState.Absent -> {
                val defaults = ModuleLayouts.defaultParams(field.operation, raw)
                val placeable = try { SidecarModules.hasOrderSlot(opened.bytes, field.operation, priority) } catch (e: XmpFormatException) { false }
                if (defaults == null || priority != 0 || !placeable || defaults.size != field.size) {
                    Resolved.Failed(EditOutcome.NO_SUCH_INSTANCE)
                } else {
                    Resolved.Found(Target(field.operation, priority, defaults, false, defaults.copyOf(), inHistory = false))
                }
            }
        }
    }

    private fun found(field: ModuleLayouts.Field, priority: Int, instance: ModuleInstance, enabled: Boolean): Resolved =
        if (!ModuleLayouts.supports(field, instance)) {
            Resolved.Failed(EditOutcome.UNSUPPORTED_MODULE_VERSION)
        } else {
            Resolved.Found(Target(field.operation, priority, instance.params, enabled, instance.params.copyOf()))
        }
}