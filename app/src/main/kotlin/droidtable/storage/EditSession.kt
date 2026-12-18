// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import java.util.IdentityHashMap
import org.w3c.dom.Document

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

    /** The module has no `IOP_FLAGS_SUPPORTS_BLENDING` (not in [EditSession.maskableOperations]) and cannot carry a mask. */
    NOT_MASKABLE,

    /** A drawn-mask edit of another instance is already pending; one save batch carries at most one. */
    MASK_SAVE_LIMIT,
}

/**
 * The replayable edit list of the UI process (Step 4d decision). The engine keeps no history
 * between requests; every preview and save replays [edits] on top of [opened], so an engine
 * process that dies loses nothing. Edits are relative to the opened sidecar and coalesce per
 * module instance: the latest value wins, and params equal to the opened ones are no edit.
 *
 * A module that the opened history does not contain (sharpen or local contrast on a default history) is edited
 * from its documented default params; its first edit switches it on, and returning to the defaults removes the edit.
 * Only the base instance (priority 0) of a standard module order can be added that way; further instances of a
 * module that is already present are added with [addInstance], like darktable's "multiple instances".
 * [raw] selects the defaults: a non-raw image (JPEG, ...) can also add exposure, white balance and color calibration,
 * whose RAW defaults depend on the camera (see [ModuleLayouts.defaultParams]).
 */
class EditSession(opened: OpenedSidecar, val raw: Boolean = true) {
    var opened: OpenedSidecar = opened
        private set

    /**
     * The open image's blending-capable module operations (protocol 11: the engine's real
     * IOP_FLAGS_SUPPORTS_BLENDING set via dd_host_blending_operations). Until the engine reports
     * it, the hardcoded [Masks.BLENDING_OPERATIONS] stands in. Which modules may carry a mask
     * ([setMask], [maskPreviewEdit]) and which rows show the mask button follows this set.
     */
    var maskableOperations: Set<String> = Masks.BLENDING_OPERATIONS

    /** Whether the open photo's workflow is scene-referred; sets the default blend colorspace of RGB modules ([defaultBlend]). */
    var sceneReferred: Boolean = true

    private val defaultBlendCache = HashMap<String, ByteArray>()

    /** The default blend blob (blendop v14, no mask) of a module the opened history lacks, decoded once per operation. */
    fun defaultBlend(operation: String): ByteArray = defaultBlendCache.getOrPut(operation) {
        XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex(operation, sceneReferred))
    }

    /**
     * Whether [target] can carry a mask edit: any instance of the opened history — with or without a blend
     * blob, since the save appends a clone carrying the edit's blendop row when the opened item has none —
     * or a module switched on in this session that the history lacks (priority 0, image-independent
     * defaults — the save appends it as a new history item with the edit's blend and mask rows).
     */
    private fun maskable(target: Target, operation: String, priority: Int): Boolean =
        operation !in ModuleLayouts.DEPRECATED_OPERATIONS &&
            (target.inHistory ||
                (!target.inHistory && target.explicit == true && priority == 0 && ModuleLayouts.canAddAbsent(operation)) ||
                isNewInstance(target, priority))

    /**
     * A further instance added in this session ([addInstance]; resolve never yields an absent instance above 0): the
     * engine duplicates the module with darktable's default blend, so it takes a mask edit like a turned-on module.
     */
    private fun isNewInstance(target: Target, priority: Int): Boolean =
        !target.inHistory && target.explicit == true && priority > 0

    /** Whether (operation, priority) is an instance added in this session that the opened history lacks. */
    fun isNewInstance(operation: String, priority: Int): Boolean =
        targets[operation to priority]?.let { isNewInstance(it, priority) } ?: false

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
        /** The instance label (multi_name) in the opened history; a pending [label] differs from it to count as an edit. */
        val baselineLabel: String = "",
        /** The label the user set; `null` leaves the opened one. */
        var label: String? = null,
        /** The opened instance's blendop_params blob; `null` when it has none (module not in history). */
        val baselineBlend: ByteArray? = null,
        /** The image's effective form list at baseline; `null` when there are none. */
        val baselineForms: List<MaskForm>? = null,
        /** The pending blend params (Roadmap_mask.md M3); `null` = the opened blend is kept. */
        var blend: ByteArray? = null,
        /** The pending complete form list; `null` = drawn forms unchanged (a parametric-only edit). */
        var masks: List<MaskForm>? = null,
    ) {
        val enabled: Boolean get() = explicit ?: (!params.contentEquals(baseline) || baselineEnabled)

        /** This instance's state moved to [p] (the base instance was deleted and this one became priority 0). */
        fun withPriority(p: Int) = Target(
            operation, p, baseline, baselineEnabled, params, explicit, inHistory, baselineLabel, label,
            baselineBlend, baselineForms, blend, masks,
        )

        fun toEdit(): SidecarEdit? {
            val labelChanged = label != null && label != baselineLabel
            val blendChanged = blend != null && (baselineBlend == null || !blend.contentEquals(baselineBlend))
            val masksChanged = masks != null && !Masks.formsEqual(masks, baselineForms)
            // mask forms require blend params in the wire edit; without a blend change the opened one rides along
            val editBlend = when {
                blendChanged -> blend
                masksChanged -> blend ?: baselineBlend
                else -> null
            }
            val editMasks = if (masksChanged) masks else null
            val plain = params.contentEquals(baseline) && enabled == baselineEnabled && !labelChanged
            return if ((plain && editBlend == null && editMasks == null) || (!inHistory && !enabled)) null
            else SidecarEdit(operation, params, priority, enabled, if (labelChanged) label else null, editBlend, editMasks)
        }
    }

    private val targets = LinkedHashMap<Pair<String, Int>, Target>()

    /**
     * Params for modules the opened history does not contain, supplied by the engine (today: the lens
     * defaults after its EXIF + Lensfun database search, dd_host_lens_defaults). Without an entry an
     * absent module falls back to [ModuleLayouts.defaultParams] or stays locked.
     */
    var absentDefaults: Map<String, ByteArray> = emptyMap()

    /**
     * The steps undone by [selectHistoryStep], in history order. [history] is the pending [edits] followed by these;
     * a new edit clears them (the usual "new branch" rule), so [history] never holds more than [EngineProtocol.MAX_EDITS]
     * steps.
     */
    private val undone = ArrayList<SidecarEdit>()

    /** The edits to replay, in the order the modules were first changed. At most [EngineProtocol.MAX_EDITS]. */
    val edits: List<SidecarEdit> get() = targets.values.mapNotNull { it.toEdit() }

    /** All editing steps of this session: the pending [edits], then the undone ones. */
    val history: List<SidecarEdit> get() = edits + undone

    /** The current position in [history]: 0 is the opened sidecar, [history].size the latest state. */
    val historyIndex: Int get() = edits.size

    /**
     * The active saved history step (the sidecar's `history_end` the session currently works on). [selectSavedStep]
     * moves it; the steps after it are only removed when the next edit materializes the truncation or a save
     * publishes it, so the history panel can jump back and forth freely meanwhile.
     */
    /**
     * Parsed sidecar documents by byte-array identity. Sidecar bytes are replaced, never mutated, so identity is a
     * safe key; the opened sidecar and its truncated variant each parse once per session. The darkroom re-reads
     * every module field on each slider release (DarkroomModel.panels), and without this cache each of those reads
     * would run a full XML parse of the sidecar on the main thread. Declared before [savedCursor]: its initializer
     * already parses the opened sidecar.
     */
    private val parsed = IdentityHashMap<ByteArray, Document>()

    /** How often [parsedOf] actually parsed; a test hook proving the cache works. */
    internal var parseCount = 0
        private set

    /** [bytes] parsed; repeated calls with the same byte array return the cached [Document]. */
    fun parsedOf(bytes: ByteArray): Document = parsed.getOrPut(bytes) { XmpCanonical.parse(bytes).also { parseCount++ } }

    /**
     * The decoded `masks_history` form snapshot per parsed document. [Masks.effectiveForms] decodes every row's
     * blobs, and the darkroom resolves every module field on each slider release and module toggle
     * (DarkroomModel.panels via showPanels), so without this cache each resolve re-decoded the whole mask history
     * on the main thread — the "Updating..." label appeared about a second after a module toggle on a photo with
     * drawn masks. Keyed by document identity like [parsed]: documents are replaced, never mutated.
     */
    private val forms = IdentityHashMap<Document, List<MaskForm>>()

    /** How often [formsOf] actually decoded the mask history; a test hook proving the cache works. */
    internal var formsCount = 0
        private set

    /** The cached [Masks.effectiveForms] of [doc]; decoded once per parsed sidecar. */
    private fun formsOf(doc: Document): List<MaskForm> = forms.getOrPut(doc) { Masks.effectiveForms(doc).also { formsCount++ } }

    /** The effective baseline's form snapshot, decoded once per sidecar version (see [formsOf]). */
    fun effectiveForms(): List<MaskForm> = formsOf(parsedOf(effectiveBytes))

    /** [Masks.maskState] of one instance on the cached baseline parse and form snapshot. */
    fun maskState(operation: String, priority: Int): MaskState? = try {
        val doc = parsedOf(effectiveBytes)
        Masks.maskState(doc, operation, priority, formsOf(doc))
    } catch (e: XmpFormatException) {
        null
    }

    private var savedCursor: Int = savedEndOf(opened)

    /**
     * True while a history compression (darktable's "compress history stack") is pending: the effective
     * baseline is the compressed sidecar, published by the next save or materialized by the next edit,
     * like a pending rewind. The rendered image does not change.
     */
    private var compressed = false
    private var compCache: ByteArray? = null

    /** True while a history compression is pending (see [compress]). */
    val isCompressed: Boolean get() = compressed

    private var endCache: Pair<OpenedSidecar, Int>? = null
    private var truncCache: Triple<OpenedSidecar, Int, ByteArray>? = null

    private fun savedEndOf(sidecar: OpenedSidecar): Int {
        endCache?.let { if (it.first === sidecar) return it.second }
        val end = try {
            SidecarModules.history(parsedOf(sidecar.bytes)).end
        } catch (e: XmpFormatException) {
            0
        }
        endCache = sidecar to end
        return end
    }

    /** The sidecar's full history step count (`history_end`). */
    val savedEnd: Int get() = savedEndOf(opened)

    /** The saved step the session is currently at (the cursor within the sidecar's history). */
    val activeSavedEnd: Int get() = savedCursor

    /** True when an older saved step is selected: the effective baseline is truncated and not saved yet. */
    val rewound: Boolean get() = savedCursor < savedEnd

    /** The opened sidecar truncated to the active saved step and compressed if [compressed]; else the full one. */
    private val effectiveBytes: ByteArray
        get() {
            if (compressed) return compCache ?: opened.bytes
            if (savedCursor >= savedEnd) return opened.bytes
            truncCache?.let { if (it.first === opened && it.second == savedCursor) return it.third }
            val truncated = SidecarModules.truncateHistory(opened.bytes, savedCursor) ?: opened.bytes
            truncCache = Triple(opened, savedCursor, truncated)
            return truncated
        }

    /**
     * The baseline the pending edits replay on: the opened sidecar, truncated to the active saved step when an
     * older one is selected and compressed while a compression is pending. Its stat and hash stay the opened
     * file's, for the conflict check.
     */
    val baseline: OpenedSidecar
        get() = if (!rewound && !compressed) opened else OpenedSidecar(effectiveBytes, opened.stat, opened.sha256)

    /**
     * Compresses the history stack like darktable desktop's "compress history stack" button: per module
     * instance only the last active item is kept and the stack is renumbered (see
     * [SidecarModules.compressHistory]). The compression is pending: it becomes the effective baseline and
     * is published by the next save or materialized by the next edit. Returns `false` when there is nothing
     * to compress or a rewind is pending (desktop compresses only with `history_end` at the top).
     */
    fun compress(): Boolean {
        if (compressed || rewound) return false
        val c = SidecarModules.compressHistory(opened.bytes) ?: return false
        compressed = true
        compCache = c
        return true
    }

    /** Cancels a pending compression; the opened sidecar is the baseline again. */
    fun clearCompress() {
        compressed = false
        compCache = null
    }

    /** The saved history the darkroom panel lists: the opened sidecar's, the compressed one while [isCompressed]. */
    fun panelHistory(): SidecarHistory = try {
        SidecarModules.history(parsedOf(if (compressed) effectiveBytes else opened.bytes))
    } catch (e: XmpFormatException) {
        SidecarHistory(0, emptyList())
    }

    /**
     * Selects saved sidecar step [end] (0 = empty history, [savedEnd] = the full sidecar): only the cursor moves.
     * The pending edits are all undone but kept in [history], and the steps after [end] are only dropped from the
     * baseline when the next edit is made or a save publishes the state. Returns `false` for an out-of-range step.
     */
    fun selectSavedStep(end: Int): Boolean {
        if (end < 0 || end > savedEnd) return false
        savedCursor = end
        selectHistoryStep(0)
        return true
    }

    /**
     * Selects pending step [index] of [history]: back on the full sidecar baseline (a saved-step selection is
     * cancelled) with the first [index] pending edits applied; later ones stay undone for redo.
     */
    fun selectPendingStep(index: Int): Boolean {
        if (index < 0 || index > history.size) return false
        savedCursor = savedEnd
        return selectHistoryStep(index)
    }

    /** The single edit, for callers that save one module at a time; `null` when there is none or several. */
    val edit: SidecarEdit? get() = edits.singleOrNull()

    /** Current value of [field] in instance [priority], or `null` if the module cannot be edited. */
    fun value(field: ModuleLayouts.Field, priority: Int = 0): Float? {
        targets[field.operation to priority]?.let { return ModuleLayouts.read(field, it.params) }
        return resolve(field, priority).let { (it as? Resolved.Found)?.target?.let { t -> ModuleLayouts.read(field, t.params) } }
    }

    /** Current string of a [ModuleLayouts.Field.string] field (lens' camera/lens), or `null` if the module cannot be edited. */
    fun stringValue(field: ModuleLayouts.Field, priority: Int = 0): String? {
        require(field.string) { "not a string field" }
        targets[field.operation to priority]?.let { return ModuleLayouts.readString(field, it.params) }
        return resolve(field, priority).let { (it as? Resolved.Found)?.target?.let { t -> ModuleLayouts.readString(field, t.params) } }
    }

    /** Sets [field] to [value] (absolute). A change to the edit list drops the undone steps and a pending rewind. */
    fun set(field: ModuleLayouts.Field, value: Float, priority: Int = 0): EditOutcome {
        val before = edits
        val outcome = applySet(field, value, priority)
        if (outcome == EditOutcome.APPLIED && !sameEdits(before, edits)) onNewBranch()
        return outcome
    }

    private fun applySet(field: ModuleLayouts.Field, value: Float, priority: Int): EditOutcome {
        require(value.isFinite()) { "value must be finite" }
        val key = field.operation to priority
        val existing = targets[key]
        val target = existing ?: when (val r = resolve(field, priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        val changed = ModuleLayouts.write(field, target.params, value)
        val explicit = if (changed.contentEquals(target.params) || target.explicit == true) target.explicit else null
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, changed, explicit,
            target.inHistory, target.baselineLabel, target.label, target.baselineBlend, target.baselineForms,
            target.blend, target.masks)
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
        val before = edits
        val outcome = applySetEnabled(operation, on, priority)
        if (outcome == EditOutcome.APPLIED && !sameEdits(before, edits)) onNewBranch()
        return outcome
    }

    /**
     * The "new branch" rule of the history panel: the first real change after jumping back removes the revoked
     * steps — the undone pending edits, and (by adopting the truncated baseline as the new opened sidecar) the
     * saved steps after the selected one.
     */
    private fun onNewBranch() {
        undone.clear()
        if (rewound || compressed) {
            opened = OpenedSidecar(effectiveBytes, opened.stat, opened.sha256)
            savedCursor = savedEnd
            compressed = false
            compCache = null
            truncCache = null
        }
    }

    private fun applySetEnabled(operation: String, on: Boolean, priority: Int): EditOutcome {
        val key = operation to priority
        val existing = targets[key]
        val target = existing ?: when (val r = resolve(representative(operation), priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, target.params, on,
            target.inHistory, target.baselineLabel, target.label, target.baselineBlend, target.baselineForms,
            target.blend, target.masks)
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

    /**
     * The instance priorities of [operation]: those in the opened history (active or not) plus pending edits,
     * sorted. Empty when the module is not in the history and has no pending edit.
     */
    fun instancePriorities(operation: String): List<Int> {
        val fromHistory = try {
            historyOf(parsedOf(effectiveBytes)).let { h -> h.items.take(h.end) }
                .filter { it.operation == operation }.map { it.priority }.toSet()
        } catch (e: XmpFormatException) {
            emptySet()
        }
        return (fromHistory + targets.keys.filter { it.first == operation }.map { it.second }).sorted()
    }

    /**
     * The user-visible `multi_name` labels of [operation]'s instances in the opened history, by priority (the last
     * item per instance wins). darktable's internal `_builtin_...` names are not labels and are left out.
     */
    fun instanceLabels(operation: String): Map<Int, String> {

        return try {

            SidecarModules.history(parsedOf(effectiveBytes)).let { h -> h.items.take(h.end) }
                .filter { it.operation == operation && it.name.isNotEmpty() && !it.name.startsWith("_builtin") }
                .associate { it.priority to it.name }
        } catch (e: XmpFormatException) {

            emptyMap()
        }
    }

    /**
     * Sets the label (multi_name) of one instance, like darktable's rename action; [label] empty clears it. A label
     * change alone is an edit of the instance. Returns [EditOutcome.NO_SUCH_INSTANCE] when the instance cannot be
     * edited at all.
     */
    fun setLabel(operation: String, priority: Int, label: String): EditOutcome {
        require(label.length <= SidecarEdit.MAX_LABEL_LENGTH) { "instance label too long" }
        val field = representative(operation)
        val key = operation to priority
        val target = targets[key] ?: when (val r = resolve(field, priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        // a module the opened history lacks has no instance to label yet (a pending new instance can be labeled:
        // the label rides along with the edit that creates the instance)
        if (!target.inHistory && !targets.containsKey(key)) return EditOutcome.NO_SUCH_INSTANCE
        val before = edits
        val previous = target.label
        target.label = label
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, target.params,
            target.explicit, target.inHistory, target.baselineLabel, label, target.baselineBlend, target.baselineForms,
            target.blend, target.masks)
        return if (exceedsLimit(target, probe)) {
            target.label = previous
            EditOutcome.TOO_MANY_EDITS
        } else {
            targets[key] = target
            if (!sameEdits(before, edits)) onNewBranch()
            EditOutcome.APPLIED
        }
    }

    /**
     * The pending edit of one instance (params, state, label and mask payload), or `null` when the
     * instance has no pending edit. The darkroom reads the mask summary from it.
     */
    fun pendingEdit(operation: String, priority: Int): SidecarEdit? = targets[operation to priority]?.toEdit()

    /** The pending or opened params blob of one instance, or `null` when it cannot be resolved. */
    fun paramsOf(operation: String, priority: Int): ByteArray? =
        targets[operation to priority]?.params
            ?: (resolve(representative(operation), priority) as? Resolved.Found)?.target?.params

    /**
     * Sets the mask edit of one instance (Roadmap_mask.md M3): [blend] is the instance's complete new
     * blendop_params (420 bytes) and [masks] the complete resulting form list, or `null` for a
     * parametric-only edit (blend without drawn forms). The edit coalesces per instance: the latest
     * mask state wins, and a state equal to the opened one removes the mask component again.
     *
     * Blending-capable modules (see [maskableOperations]) can be masked when they have an instance in the
     * opened history, or when they were switched on in this session and the history lacks them (the save then
     * appends a new history item). At most one instance can carry drawn forms in one save batch (the
     * validator rule), so a second drawn-mask edit is refused with [EditOutcome.MASK_SAVE_LIMIT].
     */
    fun setMask(operation: String, priority: Int, blend: ByteArray, masks: List<MaskForm>?): EditOutcome {
        require(blend.size == BlendParams.SIZE) { "blend params must be ${BlendParams.SIZE} bytes at version ${BlendParams.VERSION}" }
        if (operation in ModuleLayouts.DEPRECATED_OPERATIONS) return EditOutcome.NOT_MASKABLE
        if (operation !in maskableOperations) return EditOutcome.NOT_MASKABLE
        val field = representative(operation)
        val key = operation to priority
        val target = targets[key] ?: when (val r = resolve(field, priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        if (!maskable(target, operation, priority)) return EditOutcome.NO_SUCH_INSTANCE
        if (masks != null && targets.any { (k, t) -> k != key && t.toEdit()?.masks != null }) {
            return EditOutcome.MASK_SAVE_LIMIT
        }
        if (masks != null) {
            // the same rules [SidecarEdit] enforces, fail-closed before anything is pending
            require(masks.all { it.version == MaskForm.VERSION }) { "unsupported mask form version" }
            val ids = masks.map { it.formid }
            require(ids.all { it > 0 } && ids.distinct().size == ids.size) { "invalid or duplicate mask form id" }
            val b = BlendParams.parse(blend)
            if (masks.isEmpty()) require(b.maskId == 0) { "clearing all forms requires mask_id 0" }
            else if (b.maskId != 0) {
                require(masks.any { it.formid == b.maskId && it.shape == MaskType.GROUP }) {
                    "drawn mask requires its group form in the list"
                }
            }
        }
        val before = edits
        target.blend = blend.copyOf()
        target.masks = masks?.map { it.copy() }
        targets[key] = target
        if (!sameEdits(before, edits)) onNewBranch()
        return EditOutcome.APPLIED
    }

    /**
     * Replaces an instance's whole params blob (retouch's `rt_forms` array is not a single field, so it has no
     * [ModuleLayouts.Field]); the scalar fields still go through [set]. Same resolve and edit-limit rules.
     */
    fun setParams(operation: String, priority: Int, params: ByteArray): EditOutcome {
        val field = representative(operation)
        require(params.size == field.size) { "unexpected parameter size" }
        val before = edits
        val outcome = applySetParams(operation, priority, params)
        if (outcome == EditOutcome.APPLIED && !sameEdits(before, edits)) onNewBranch()
        return outcome
    }

    private fun applySetParams(operation: String, priority: Int, params: ByteArray): EditOutcome {
        val key = operation to priority
        val existing = targets[key]
        val target = existing ?: when (val r = resolve(representative(operation), priority)) {
            is Resolved.Found -> r.target
            is Resolved.Failed -> return r.outcome
        }
        val probe = Target(target.operation, target.priority, target.baseline, target.baselineEnabled, params.copyOf(),
            target.explicit, target.inHistory, target.baselineLabel, target.label, target.baselineBlend,
            target.baselineForms, target.blend, target.masks)
        if (exceedsLimit(target, probe)) return EditOutcome.TOO_MANY_EDITS
        target.params = params.copyOf()
        targets[key] = target
        return EditOutcome.APPLIED
    }

    /**
     * The wire edit of (operation, priority) with [values] written into its params, without applying it — for
     * rendering a preview of an in-progress editor state (the graduated density view's preview button). The pending
     * state is untouched. `null` when the instance cannot be resolved or the result is no edit.
     */
    fun paramsPreviewEdit(operation: String, priority: Int, values: List<Pair<ModuleLayouts.Field, Float>>): SidecarEdit? {
        require(values.all { it.first.operation == operation && it.second.isFinite() }) { "fields of $operation with finite values" }
        val key = operation to priority
        val target = targets[key] ?: (resolve(representative(operation), priority) as? Resolved.Found)?.target ?: return null
        var changed = target.params
        for ((field, value) in values) changed = ModuleLayouts.write(field, changed, value)
        val explicit = if (changed.contentEquals(target.params) || target.explicit == true) target.explicit else null
        val savedParams = target.params
        val savedExplicit = target.explicit
        target.params = changed
        target.explicit = explicit
        val edit = target.toEdit()
        target.params = savedParams
        target.explicit = savedExplicit
        return edit
    }

    /**
     * The wire edit of (operation, priority) with the whole params blob [params] swapped in, without applying it —
     * the whole-params counterpart of [paramsPreviewEdit], for rendering a preview of an in-progress editor state
     * that edits the blob as a whole (the denoise wavelet curve editor's x/y arrays, like retouch's `rt_forms`).
     * The pending state is untouched. `null` when the instance cannot be resolved or the result is no edit.
     */
    fun paramsPreviewEdit(operation: String, priority: Int, params: ByteArray): SidecarEdit? {
        require(params.size == representative(operation).size) { "unexpected parameter size" }
        val key = operation to priority
        val target = targets[key] ?: (resolve(representative(operation), priority) as? Resolved.Found)?.target ?: return null
        val explicit = if (params.contentEquals(target.params) || target.explicit == true) target.explicit else null
        val savedParams = target.params
        val savedExplicit = target.explicit
        target.params = params.copyOf()
        target.explicit = explicit
        val edit = target.toEdit()
        target.params = savedParams
        target.explicit = savedExplicit
        return edit
    }

    /**
     * The wire edit the mask state ([blend], [masks]) of (operation, priority) would produce, without applying
     * it — for rendering a mask preview of the in-progress editor state. `null` when the instance cannot be
     * masked or the state equals the opened one (then no mask edit is needed for the preview).
     */
    fun maskPreviewEdit(operation: String, priority: Int, blend: ByteArray, masks: List<MaskForm>?): SidecarEdit? {
        if (operation in ModuleLayouts.DEPRECATED_OPERATIONS) return null
        if (operation !in maskableOperations) return null
        val field = representative(operation)
        val key = operation to priority
        val target = targets[key] ?: (resolve(field, priority) as? Resolved.Found)?.target ?: return null
        if (!maskable(target, operation, priority)) return null
        val savedBlend = target.blend
        val savedMasks = target.masks
        target.blend = blend.copyOf()
        target.masks = masks?.map { it.copy() }
        val edit = target.toEdit()
        target.blend = savedBlend
        target.masks = savedMasks
        return edit
    }

    /**
     * The wire edit of (operation, priority) with [params], [blend] and [masks] swapped in and the module switched
     * on, without applying it — for rendering a full effect preview of an in-progress editor state (the retouch
     * editor's preview button: the drawn forms and `rt_forms` as they are now). The pending state is untouched.
     * `null` when the instance cannot be resolved or the result is no edit.
     */
    fun retouchPreviewEdit(operation: String, priority: Int, params: ByteArray, blend: ByteArray, masks: List<MaskForm>?): SidecarEdit? {
        if (operation in ModuleLayouts.DEPRECATED_OPERATIONS) return null
        if (operation !in maskableOperations) return null
        val field = representative(operation)
        val key = operation to priority
        val target = targets[key] ?: (resolve(field, priority) as? Resolved.Found)?.target ?: return null
        if (!maskable(target, operation, priority)) return null
        val savedParams = target.params
        val savedBlend = target.blend
        val savedMasks = target.masks
        val savedExplicit = target.explicit
        target.params = params.copyOf()
        target.blend = blend.copyOf()
        target.masks = masks?.map { it.copy() }
        target.explicit = true // the preview renders the module on, like the retouch editor's accept does
        val edit = target.toEdit()
        target.params = savedParams
        target.blend = savedBlend
        target.masks = savedMasks
        target.explicit = savedExplicit
        return edit
    }

    /**
     * The distinct operations of the opened history's active items, in history order — used to list the
     * deprecated modules a photo already uses (rendered/exported, shown as headers, never editable).
     */
    fun historyOperations(): List<String> = try {
        SidecarModules.history(parsedOf(opened.bytes)).let { h -> h.items.take(h.end).map { it.operation } }.distinct()
    } catch (e: XmpFormatException) {
        emptyList()
    }

    /** The current label of one instance: the pending rename, else the opened history's multi_name. */
    fun labelOf(operation: String, priority: Int): String {
        targets[operation to priority]?.let { return it.label ?: it.baselineLabel }
        return try { baselineOf(parsedOf(effectiveBytes), operation, priority).label } catch (e: XmpFormatException) { "" }
    }

    /** The priority [addInstance] gives the next instance of [operation], or null when it has none to start from. */
    fun nextInstancePriority(operation: String): Int? = instancePriorities(operation).maxOrNull()?.plus(1)

    /**
     * Adds another instance of [operation], switched on, as one pending edit at the next free priority — darktable's
     * multi-instance menu: [copy] = "duplicate instance" starts from instance [source]'s current params (its pending
     * state), otherwise "new instance" starts from the module's defaults: [defaults] (the engine's
     * `dt_iop_reload_defaults` for this photo, darktable's new-instance params), else [absentDefaults] or
     * [ModuleLayouts.defaultParams]; without any (image-dependent defaults on a RAW) no new instance is made.
     */
    fun addInstance(operation: String, source: Int? = null, copy: Boolean = true, defaults: ByteArray? = null): EditOutcome {
        val field = representative(operation)
        val existing = instancePriorities(operation)
        if (existing.isEmpty()) return EditOutcome.NO_SUCH_INSTANCE
        val priority = existing.max() + 1
        if (targets.containsKey(operation to priority)) return EditOutcome.NO_SUCH_INSTANCE
        val params = if (copy) {
            val from = source ?: existing.first()
            if (from !in existing) return EditOutcome.NO_SUCH_INSTANCE
            (targets[operation to from] ?: (resolve(field, from) as? Resolved.Found)?.target)?.params?.copyOf()
                ?: return EditOutcome.NO_SUCH_INSTANCE
        } else {
            (defaults ?: absentDefaults[operation] ?: ModuleLayouts.defaultParams(operation, raw, sceneReferred))
                ?.takeIf { it.size == field.size }?.copyOf() ?: return EditOutcome.NO_SUCH_INSTANCE
        }
        if (edits.size >= EngineProtocol.MAX_EDITS) return EditOutcome.TOO_MANY_EDITS
        targets[operation to priority] =
            Target(operation, priority, params, false, params.copyOf(), explicit = true, inHistory = false,
                baselineLabel = "")
        onNewBranch()
        return EditOutcome.APPLIED
    }

    /** True once an instance of the opened history was deleted in this session (a change even without edits). */
    var instancesDeleted = false
        private set

    /** The sidecar as read from the file (before any deletion was folded into [opened]), for [reset]. */
    private var fileSidecar: OpenedSidecar = opened

    /**
     * Deletes instance [priority] of [operation] like darktable's multi-instance "delete": only while another
     * instance remains. An instance added in this session simply disappears; one of the opened history is removed
     * from the baseline ([SidecarModules.removeInstance]: its history items and masks snapshots, the stack
     * renumbered), folded into [opened] like a rewind on the next edit — published by the next save, undone by
     * [reset]. Deleting the base instance makes the first remaining one priority 0, its pending edit included.
     */
    fun deleteInstance(operation: String, priority: Int): EditOutcome {
        val all = instancePriorities(operation)
        if (priority !in all || all.size < 2) return EditOutcome.NO_SUCH_INSTANCE
        val inHistory = try {
            historyOf(parsedOf(effectiveBytes)).items.any { it.operation == operation && it.priority == priority }
        } catch (e: XmpFormatException) {
            return EditOutcome.MALFORMED_SIDECAR
        }
        if (!inHistory) {
            targets.remove(operation to priority)
            undone.clear()
            return EditOutcome.APPLIED
        }
        val historyOrder = historyOf(parsedOf(effectiveBytes)).items
            .filter { it.operation == operation && it.priority != priority }.map { it.priority }.distinct()
        // darktable: deleting priority 0 makes the first remaining instance in the history the base
        val newBase = if (priority == 0) historyOrder.firstOrNull() else null
        val bytes = SidecarModules.removeInstance(effectiveBytes, operation, priority, newBase)
            ?: return EditOutcome.NO_SUCH_INSTANCE
        opened = OpenedSidecar(bytes, opened.stat, opened.sha256)
        savedCursor = savedEnd
        compressed = false
        compCache = null
        truncCache = null
        undone.clear()
        targets.remove(operation to priority)
        // the base was deleted: the new base (a history instance, else the first instance added in this session)
        // continues at priority 0 with its pending edit
        val promoted = if (priority == 0) newBase ?: all.firstOrNull { it != 0 } else null
        if (promoted != null) targets.remove(operation to promoted)?.let { targets[operation to 0] = it.withPriority(0) }
        instancesDeleted = true
        return EditOutcome.APPLIED
    }

    /** Whether the baseline differs from the sidecar file: a rewind, a pending compression or a deleted instance. */
    val baselineChanged: Boolean get() = rewound || compressed || instancesDeleted

    /** Drops the pending edit of one module instance (its sliders return to the opened values). */
    fun discard(operation: String, priority: Int = 0) {
        targets.remove(operation to priority)
        undone.removeAll { it.operation == operation && it.priority == priority }
    }

    /**
     * Drops all pending edits, a saved-step selection, a pending compression and deleted instances: back to the
     * sidecar file.
     */
    fun reset() {
        clearCompress()
        if (instancesDeleted) {
            opened = fileSidecar
            instancesDeleted = false
            truncCache = null
        }
        selectSavedStep(savedEnd)
    }

    /**
     * Moves the editing state to step [index] of [history] (0 = the opened sidecar): the steps after it are undone,
     * the steps before it stay. Going forward again restores previously undone steps (redo). Returns `false` for an
     * out-of-range index, changing nothing.
     */
    fun selectHistoryStep(index: Int): Boolean {
        val all = history
        if (index < 0 || index > all.size) return false
        restore(all.take(index))
        undone.clear()
        undone.addAll(all.drop(index))
        return true
    }

    /**
     * Whether the current [history] still starts with [prefix] (a captured snapshot's history,
     * docs/snapshot-comparison.md): the snapshot's rollback is only meaningful while the session has
     * not branched away from the captured steps.
     */
    fun historyStartsWith(prefix: List<SidecarEdit>): Boolean =
        prefix.size <= history.size && sameEdits(history.take(prefix.size), prefix)

    /**
     * Rollback to a captured snapshot state (docs/snapshot-comparison.md, decided 2026-11-24): selects
     * the saved sidecar step [savedStep] and the pending step [index] (the full captured state), then
     * PERMANENTLY drops the steps after them — the undone steps are cleared, not kept for redo, unlike
     * [selectHistoryStep]. Returns `false` for out-of-range values, changing nothing.
     */
    fun rollbackTo(savedStep: Int, index: Int): Boolean {
        if (savedStep < 0 || savedStep > savedEnd) return false
        val all = history
        if (index < 0 || index > all.size) return false
        if (!selectSavedStep(savedStep)) return false
        if (!selectHistoryStep(index)) return false
        undone.clear()
        return true
    }

    /** Rebuilds the pending targets from [list], keeping their order. */
    private fun restore(list: List<SidecarEdit>) {
        targets.clear()
        for (e in list) {
            when (val r = resolve(representative(e.operation), e.priority)) {
                is Resolved.Found -> {
                    val t = r.target
                    t.params = e.params.copyOf()
                    t.explicit = e.enabled
                    t.label = e.name
                    t.blend = e.blend?.copyOf()
                    t.masks = e.masks?.map { it.copy() }
                    targets[e.operation to e.priority] = t
                }
                is Resolved.Failed -> Unit
            }
        }
    }

    private fun sameEdits(a: List<SidecarEdit>, b: List<SidecarEdit>): Boolean =
        a.size == b.size && a.zip(b).all { (x, y) ->
            x.operation == y.operation && x.priority == y.priority && x.enabled == y.enabled &&
                x.params.contentEquals(y.params) && sameBytes(x.blend, y.blend) && Masks.formsEqual(x.masks, y.masks)
        }

    /** Whether the pending [edits] are identical to [other] (same steps, params, enabled, blend, masks). */
    fun sameEditsAs(other: List<SidecarEdit>): Boolean = sameEdits(edits, other)

    /** Whether two edit lists are identical — the comparison [edits] uses against the baseline. */
    fun sameEditLists(a: List<SidecarEdit>, b: List<SidecarEdit>): Boolean = sameEdits(a, b)

    private fun sameBytes(a: ByteArray?, b: ByteArray?): Boolean =
        (a == null && b == null) || (a != null && b != null && a.contentEquals(b))

    /** Continues from the sidecar that a verified save just published; the pending edits are now part of it. */
    fun rebase(published: OpenedSidecar) {
        opened = published
        fileSidecar = published
        instancesDeleted = false
        targets.clear()
        undone.clear()
        savedCursor = savedEnd
        compressed = false
        compCache = null
        endCache = null
        truncCache = null
    }

    private sealed class Resolved {
        class Found(val target: Target) : Resolved()
        class Failed(val outcome: EditOutcome) : Resolved()
    }

    private fun resolveFailure(field: ModuleLayouts.Field, priority: Int): EditOutcome =
        (resolve(field, priority) as? Resolved.Failed)?.outcome ?: EditOutcome.NO_SUCH_INSTANCE

    /** The field-independent part of [resolve] for one instance of one parsed document. */
    private class Baseline(
        val state: InstanceState,
        val label: String,
        val blend: ByteArray?,
        val forms: List<MaskForm>?,
        val placeable: Boolean,
    )

    /**
     * [Baseline]s per parsed document and instance. DarkroomModel.panels resolves every field of every module on
     * each slider release, and each resolve walked the whole history (instance state, label, blend decode) again:
     * about 40 ms per panels() on a desktop JVM, so a reset of 8 color equalizer nodes froze the phone's main thread
     * into an ANR. Keyed by document identity like [forms]: documents are replaced, never mutated.
     */
    private val baselines = IdentityHashMap<Document, HashMap<Pair<String, Int>, Baseline>>()

    private val histories = IdentityHashMap<Document, SidecarHistory>()

    /** How often [baselineOf] actually walked the history for one instance; a test hook proving the cache works. */
    internal var baselineCount = 0
        private set

    /** [SidecarModules.history] of [doc], parsed once per document (see [baselines]). */
    private fun historyOf(doc: Document): SidecarHistory = histories.getOrPut(doc) { SidecarModules.history(doc) }

    private fun baselineOf(doc: Document, operation: String, priority: Int): Baseline =
        baselines.getOrPut(doc) { HashMap() }.getOrPut(operation to priority) {
            val state = SidecarModules.instanceState(doc, operation, priority)
            baselineCount++
            val inHistory = state is InstanceState.Active || (state is InstanceState.Disabled && state.instance != null)
            Baseline(
                state = state,
                label = try { SidecarModules.labelOf(doc, operation, priority) } catch (e: XmpFormatException) { "" },
                blend = if (!inHistory) null else try {
                    Masks.maskState(doc, operation, priority, formsOf(doc))?.blend?.toByteArray()
                } catch (e: XmpFormatException) { null },
                forms = if (!inHistory) null else try { formsOf(doc).ifEmpty { null } } catch (e: XmpFormatException) { null },
                placeable = state == InstanceState.Absent &&
                    try { SidecarModules.hasOrderSlot(doc, operation, priority) } catch (e: XmpFormatException) { false },
            )
        }

    private fun resolve(field: ModuleLayouts.Field, priority: Int): Resolved {
        val base = try {
            baselineOf(parsedOf(effectiveBytes), field.operation, priority)
        } catch (e: XmpFormatException) {
            return Resolved.Failed(EditOutcome.MALFORMED_SIDECAR)
        }
        return when (val state = base.state) {
            is InstanceState.Active -> found(field, priority, state.instance, true, base)
            is InstanceState.Disabled ->
                state.instance?.let { found(field, priority, it, false, base) } ?: Resolved.Failed(EditOutcome.NO_SUCH_INSTANCE)
            InstanceState.Absent -> {
                val defaults = absentDefaults[field.operation] ?: ModuleLayouts.defaultParams(field.operation, raw, sceneReferred)
                if (defaults == null || priority != 0 || !base.placeable || defaults.size != field.size) {
                    Resolved.Failed(EditOutcome.NO_SUCH_INSTANCE)
                } else {
                    Resolved.Found(Target(field.operation, priority, defaults, false, defaults.copyOf(), inHistory = false))
                }
            }
        }
    }

    private fun found(field: ModuleLayouts.Field, priority: Int, instance: ModuleInstance, enabled: Boolean,
                        base: Baseline): Resolved =
        if (!ModuleLayouts.supports(field, instance)) {
            Resolved.Failed(EditOutcome.UNSUPPORTED_MODULE_VERSION)
        } else {
            Resolved.Found(Target(field.operation, priority, instance.params, enabled, instance.params.copyOf(),
                baselineLabel = base.label, baselineBlend = base.blend?.copyOf(), baselineForms = base.forms))
        }
}