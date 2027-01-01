// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.BlendParams
import droidtable.storage.ColorCalibration
import droidtable.storage.ColorHarmonizerMath
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.GroupPoint
import droidtable.storage.MaskPoints
import droidtable.storage.InstanceState
import droidtable.storage.MaskForm
import droidtable.storage.MaskMode
import droidtable.storage.MaskState
import droidtable.storage.MaskType
import droidtable.storage.Masks
import droidtable.storage.ModuleLayouts
import droidtable.storage.ImageOrientation
import droidtable.storage.ImageOptions
import droidtable.storage.ColorProfiles
import droidtable.storage.RawModules
import droidtable.storage.OrientationAction
import droidtable.storage.OpenedSidecar
import droidtable.storage.PipelineOrder
import droidtable.storage.SidecarEdit
import droidtable.storage.SidecarHistoryItem
import droidtable.storage.SidecarModules
import droidtable.storage.XmpFormatException
import kotlin.math.abs

class SliderModel(
    val field: ModuleLayouts.Field,
    val value: Float,
    val enabled: Boolean,
    /** `false` for controls darktable hides: the other mode's sliders, dependent CAT controls, other tabs. */
    val visible: Boolean = true,
    /** Enum values of [field]'s choices this photo does not offer (darktable lists them only for some sensors). */
    val hiddenChoices: Set<Int> = emptySet(),
    /** The module instance this slider edits (see [ModulePanel.instance]). */
    val instance: Int = 0,
    /** The label shown; darktable renames some controls per photo (ashift's lens shifts on a turned image). */
    val label: String = field.label,
) {
    /** The slider's range: darktable's soft range, widened to the value and kept inside the hard range. */
    val range: ClosedFloatingPointRange<Float>
        get() = minOf(this.field.softMin, value).coerceAtLeast(this.field.min)..maxOf(this.field.softMax, value).coerceAtMost(this.field.max)

    val valueText: String get() = "%.${this.field.decimals}f".format(value * this.field.displayScale + this.field.displayOffset)
    val text: String get() = "$label: $valueText"

    /** Numeric entry uses display units, and can reach the hard range beyond the slider's soft range. */
    fun parseValue(text: String): Float? =
        ValueEntry.parse(text, field.min, field.max, field.displayScale, field.displayOffset)

    /** A drag only shows its value and edits (re-rendering the preview) once the slider is released. */
    val commitsOnRelease: Boolean get() = true

    /** This slider showing [value] instead (the value under the finger of a drag not yet committed). */
    fun showing(value: Float) = SliderModel(field, value, enabled, visible, hiddenChoices, instance, label)
}

/** Which module cards are expanded in the darkroom. Purely visual: it never changes a module's on/off state or params. */
data class ExpandedModules(val open: Set<String> = emptySet()) {
    fun isOpen(moduleId: String) = moduleId in open

    fun toggle(moduleId: String) = ExpandedModules(if (moduleId in open) open - moduleId else open + moduleId)
}

/** One module of the darkroom: its sliders and whether it has a pending edit. */
class ModulePanel(
    val id: String,
    val title: String,
    val sliders: List<SliderModel>,
    val edited: Boolean,
    /** Whether the module is switched on in the pending state. */
    val on: Boolean = true,
    /** Read-only information and warnings shown above the controls. */
    val notes: List<String> = emptyList(),
    /** The module's tabs (empty: none) and the selected one. */
    val pages: List<String> = emptyList(),
    val page: String? = null,
    /** The instance this card edits (darktable's multiple instances each get their own card; [id] carries it as `module#priority`). */
    val instance: Int = 0,
    /** Whether the photo has this module in an editable layout (the switch works even while the controls are locked). */
    val editable: Boolean = sliders.any { it.enabled },
    /** Orientation only: whether rotate and flip can be applied (the current orientation is known). */
    val canTransform: Boolean = true,
    /** darktable's operation name (`bilat` for local contrast, ...). */
    val operation: String = id,
    /** Rotate and perspective only: whether "Edit" (the full-screen straightening editor) can open. */
    val canStraighten: Boolean = false,
    /** Rotate and perspective only: the method of the remembered perspective structure (`null`: none, the fit buttons wait). */
    val structure: PerspectiveEditor.Method? = null,
    /** Denoise (profiled) only: whether "Edit denoise" (the full-screen wavelet curve editor) can open — the wavelet modes only. */
    val canEditWaveletCurves: Boolean = false,
    /**
     * The instance's mask state for the card's "Masks" button (Roadmap_mask.md M3); `null` when the
     * module cannot carry a mask (not in [blendingOps]) or has no instance in the history.
     */
    val mask: MaskSummary? = null,
    /** The module's own name ([title] without the instance label or number); empty: [title] is all name. */
    val name: String = "",
    /** How many instances the module has; "Delete instance" needs another one to remain (darktable's rule). */
    val instanceCount: Int = 1,
    /** `false` for darktable's one-instance modules without an on/off button (rawprepare, demosaic, colorin, colorout). */
    val switchable: Boolean = true,
) {
    /** `false` when the opened history cannot take edits for this module; the controls are shown but disabled. */
    val available: Boolean get() = editable

    /**
     * What [title] adds to the module's name: the instance label (`(label)`) or number (`2`), which the card shows
     * in a quieter color, like desktop's module header; empty for a plain module.
     */
    val instanceSuffix: String
        get() = if (name.isEmpty() || !title.startsWith(name)) "" else title.removePrefix(name).trim()
}

/**
 * One module instance's mask summary for the card: the mode bits and the drawn form count of the
 * pending (or opened) mask state, and whether a mask edit is pending. Read-only display; the
 * full-screen editor is [DarkroomModel.openMaskEditor].
 */
data class MaskSummary(
    val drawn: Boolean, val parametric: Boolean, val formCount: Int, val edited: Boolean,
    /** A raster mask (another module's mask, e.g. an external raster file) is the blend's mask. */
    val raster: Boolean = false,
) {
    /** Whether the instance currently carries a mask — saved (drawn, parametric or raster) or a pending mask edit. */
    val active: Boolean get() = drawn || parametric || raster || edited
}

/** One row of the history panel: a saved sidecar history step ([saved]) or a pending edit step. */
data class HistoryStep(val label: String, val operation: String?, val saved: Boolean, val current: Boolean)

/** One raster-mask source a module's blend can point at (blend_gui.c's raster combo entries). */
data class RasterSource(val operation: String, val priority: Int, val label: String)

/** The crop card: the box, the dropdown index, the portrait toggle and the margins (0..1 from each image border). */
data class CropState(
    val box: CropBox,
    val aspectIndex: Int,
    val portrait: Boolean,
    val margins: Map<CropGeometry.Edge, Float>,
    /** Whether the card's controls and "Edit crop" work: crop is editable and the preview's frame size is known. */
    val editable: Boolean,
)

/**
 * What a preview's frame depends on: the resolved orientation, the crop box and the rotate and perspective params it was
 * rendered with ([ashift] `null` while that module is off).
 */
data class CropFrameKey(val orientation: Int?, val box: CropBox, val ashift: AshiftGeometry.Params? = null)

/**
 * What the darkroom shows and edits, on top of an [EditSession]. White balance and color calibration follow the
 * rules of [ColorCalibration]: only one of them adapts the white balance. Pure JVM logic; the Compose screens only
 * render it.
 */
class DarkroomModel(val session: EditSession) {
    private class Module(
        val id: String,
        val title: String,
        val operation: String,
        val fields: List<ModuleLayouts.Field>,
        val pages: List<String> = emptyList(),
        /** IOP_FLAGS_ONE_INSTANCE and hide_enable_button: no instance menu, no rename, no on/off button. */
        val alwaysOn: Boolean = false,
    )

    /**
     * Protocol 23: what the GUIs of rawprepare, demosaic and colorin show for the photo (sensor, flags, image
     * profiles), reported by the engine after the first preview; `null` until then ([RawModules] assumes a Bayer RAW).
     */
    var imageOptions: ImageOptions? = null

    /** Whether the view model has asked for [imageOptions] for this photo (once per opened photo). */
    var imageOptionsRequested: Boolean = false

    /**
     * Whether rotate and perspective needs this photo's defaults from the engine: the history has no ashift instance,
     * so desktop's `reload_defaults` would take the focal length and crop factor from EXIF (ashift.c) instead of the
     * image-independent 28 mm / 1 of [ModuleLayouts.defaultParams].
     */
    fun wantsAshiftDefaults(): Boolean =
        session.instancePriorities(ASHIFT_OPERATION).isEmpty() && ASHIFT_OPERATION !in session.absentDefaults

    /** Adopts the engine's ashift defaults for this photo (dd_host_module_defaults); false when they do not fit. */
    fun adoptAshiftDefaults(defaults: ByteArray): Boolean {
        if (defaults.size != ModuleLayouts.ASHIFT_SIZE || !wantsAshiftDefaults()) return false
        session.absentDefaults = session.absentDefaults + (ASHIFT_OPERATION to defaults.copyOf())
        return true
    }

    private val selectedPages = HashMap<String, String>()
    private var ccState: ColorCalibration.GuiState? = null

    /**
     * Protocol 11: the open image's blending-capable module operations — the engine's real
     * IOP_FLAGS_SUPPORTS_BLENDING set (dd_host_blending_operations), stored on the session. Until the
     * engine reports it, the hardcoded [Masks.BLENDING_OPERATIONS] stands in. Which module rows show
     * the "Masks" button (including missing-module headers) follows this set, so every module
     * darktable can mask gets the button here too.
     */
    var blendingOps: Set<String>
        get() = session.maskableOperations
        set(value) { session.maskableOperations = value }

    /** The module a card id belongs to: card ids carry the instance as `module#priority` (base instance: plain id). */
    private fun moduleOf(panelId: String) = MODULES.firstOrNull { it.id == panelId.substringBefore('#') }

    /**
     * The darktable operation a card id edits. Card ids are not always the operation name (`colorBalanceRgb`
     * vs `colorbalancergb`, `localContrast` vs `bilat`, ...), so anything sent to the engine or the session as
     * an operation must go through this, not the raw id prefix.
     */
    fun operationOf(panelId: String): String = moduleOf(panelId)?.operation ?: panelId.substringBefore('#')

    /** The instance a card id edits: `module#priority`, or 0 for the base instance's plain id. */
    fun instanceOf(panelId: String) = panelId.substringAfter('#', "0").toIntOrNull() ?: 0

    /** "Add instance" on a module card: another instance of the module gets its own card, like darktable's multiple instances. */
    /**
     * The card's "+" menu (darktable's multi-instance menu): [copy] = "duplicate instance" copies this card's
     * instance — its params and its blend, a drawn mask as a new group over the same shapes like
     * `dt_masks_iop_use_same_as` — otherwise "new instance" starts from the module's defaults and default blend.
     */
    fun addModuleInstance(panelId: String, copy: Boolean = true, defaults: ByteArray? = null): EditOutcome {
        val module = moduleOf(panelId) ?: return EditOutcome.NO_SUCH_INSTANCE
        if (module.alwaysOn) return EditOutcome.NO_SUCH_INSTANCE
        val source = instanceOf(panelId)
        val priority = session.nextInstancePriority(module.operation) ?: return EditOutcome.NO_SUCH_INSTANCE
        val outcome = session.addInstance(module.operation, source, copy, defaults)
        if (outcome != EditOutcome.APPLIED) return outcome
        // the engine's duplicate takes the blend of the module's lowest instance, so the blend is always explicit
        if (blendable(module.operation)) {
            if (copy) copyBlend(module.operation, source, priority)
            else session.setMask(module.operation, priority, session.defaultBlend(module.operation), null)
        }
        return outcome
    }

    private fun blendable(operation: String) =
        operation in blendingOps && operation !in ModuleLayouts.DEPRECATED_OPERATIONS && operation != RETOUCH

    /** Gives new instance [to] the blend of instance [from]; a drawn mask is shared through a new group (use_same_as). */
    private fun copyBlend(operation: String, from: Int, to: Int) {
        val state = maskStateOf(operation, from)
        val blend = BlendParams.parse(state?.blend?.toByteArray() ?: session.defaultBlend(operation))
        val group = state?.group
        if (group == null) {
            // no drawn group to share: the blend without a drawn-mask reference, no forms involved
            if (blend.maskId != 0) {
                blend.maskId = 0
                blend.maskMode = blend.maskMode and MaskMode.MASK.inv()
            }
            session.setMask(operation, to, blend.toByteArray(), null)
            return
        }
        val forms = session.pendingEdit(operation, from)?.masks ?: session.effectiveForms()
        val id = (forms.maxOfOrNull { it.formid } ?: 0) + 1
        // the same shapes, each child pointing at the new group (dt_masks_group_add_form sets parentid)
        val points = group.points.filterIsInstance<GroupPoint>().map { it.copy(parentId = id) }
        val copyGroup = MaskForm(0, id, group.type, "group `$operation'", group.version, group.source.copyOf(),
            MaskPoints.encode(points), points.size)
        blend.maskId = id
        // one drawn-mask edit per save: when another instance already has one pending, the copy keeps no mask
        if (session.setMask(operation, to, blend.toByteArray(), forms + copyGroup) == EditOutcome.MASK_SAVE_LIMIT) {
            notice = "The copy has no mask: another instance's drawn mask is waiting for Save XMP."
        }
    }

    /** The retouch card's summary of the wavelet scales, which "Edit retouch" sets on its decompose bar. */
    private fun retouchScalesNote(instance: Int): String {
        fun read(f: ModuleLayouts.Field) = Math.round(session.value(f, instance) ?: 0f)
        val num = read(ModuleLayouts.RT_NUM_SCALES)
        return "Wavelet scales: $num, current: ${RetouchScales.scaleName(read(ModuleLayouts.RT_CURR_SCALE), num)}, " +
            "merge from: ${read(ModuleLayouts.RT_MERGE_FROM)} (set in Edit retouch)"
    }

    /** The card's "delete instance" (only while another instance remains). */
    fun deleteModuleInstance(panelId: String): EditOutcome {
        val module = moduleOf(panelId) ?: return EditOutcome.NO_SUCH_INSTANCE
        return session.deleteInstance(module.operation, instanceOf(panelId))
    }

    /** The pencil button on a card: renames the instance (multi_name), like darktable's rename action. */
    fun renameInstance(panelId: String, label: String): EditOutcome {
        val module = moduleOf(panelId) ?: return EditOutcome.NO_SUCH_INSTANCE
        if (module.alwaysOn) return EditOutcome.NO_SUCH_INSTANCE
        return session.setLabel(module.operation, instanceOf(panelId), label.trim())
    }

    /** Collapsed dropdown sections per module; sigmoid's "display luminance" and "primaries" start collapsed. */
    private val collapsedSections = HashMap<String, MutableSet<String>>()
    private val defaultCollapsedSections = mapOf(
        SIGMOID to setOf(ModuleLayouts.SG_DISPLAY_LUMINANCE_SECTION, ModuleLayouts.SG_PRIMARIES_SECTION),
        COLOR_EQUALIZER to setOf(CE_OPTIONS_SECTION),
        // agx.c's collapsible sections start closed (expand_curve_graph, expand_curve_advanced, expand_look_params)
        AGX to setOf(ModuleLayouts.AGX_SECTION_GRAPH, ModuleLayouts.AGX_SECTION_ADVANCED, ModuleLayouts.AGX_SECTION_LOOK),
        // demosaic.c's collapsible "capture sharpen controls" (plugins/darkroom/demosaic/expand_capture, off)
        DEMOSAIC to setOf(ModuleLayouts.DM_SECTION_CAPTURE),
    )

    fun isSectionCollapsed(moduleId: String, section: String): Boolean =
        (collapsedSections[moduleId] ?: defaultCollapsedSections[moduleId] ?: emptySet()).contains(section)

    /** Expands or collapses a dropdown section of a module card. */
    fun toggleSection(moduleId: String, section: String) {
        val set = collapsedSections.getOrPut(moduleId) {
            (defaultCollapsedSections[moduleId] ?: emptySet()).toMutableSet()
        }
        if (!set.remove(section)) set.add(section)
    }

    /**
     * darktable's flags of the photo's own orientation (0..7, see [ImageOrientation]), read from the RAW; `null` when
     * unknown. Needed to rotate or flip a photo whose orientation is still "auto".
     */
    var imageOrientation: Int? = null

    /**
     * Whether the RAW is assumed to have an X-Trans sensor (a Fujifilm `.raf`; see [isXTrans]). darktable does not
     * offer guided laplacians highlight reconstruction there.
     */
    var xTrans: Boolean = false

    /**
     * Whether the lens card's switch works although the opened history has no lens instance: the engine can
     * still be asked for this photo's lens defaults (its EXIF + Lensfun database search). Set by the view
     * model when the photo is opened; cleared when the search finds nothing, which leaves the card disabled.
     */
    var lensSearchable: Boolean = false

    /**
     * Whether filmic rgb's switch works although the opened history has no filmic instance on a RAW: its defaults
     * depend on the photo (reload_defaults: exposure bias, workflow), so the view model asks the engine for them
     * (dd_host_module_defaults) when the module is switched on.
     */
    var filmicSearchable: Boolean = false

    /**
     * Enum values darktable's highlights.c `reload_defaults` leaves out of the method menu: a non-raw image only has
     * "clip highlights" (its pipeline always clips), an X-Trans RAW has no guided laplacians.
     */
    private fun hiddenChoices(f: ModuleLayouts.Field, instance: Int = 0): Set<Int> = when {
        f.operation == "demosaic" || f.operation == "colorin" || f.operation == "colorout" ->
            RawModules.hiddenChoices(f, Math.round(session.value(f, instance) ?: f.neutral), imageOptions)
        f != ModuleLayouts.HIGHLIGHTS_MODE -> emptySet()
        !session.raw -> f.values!!.filter { it != ModuleLayouts.HL_CLIP_MODE }.toSet()
        xTrans -> setOf(ModuleLayouts.HL_LAPLACIAN_MODE)
        else -> emptySet()
    }
    private fun resolvedOrientation(): Int? =
        Math.round(read(ModuleLayouts.ORIENTATION)).let { if (it == ImageOrientation.AUTO) imageOrientation else it }

    /**
     * Applies a rotate or flip button to the current orientation (an "auto" one is resolved from the photo first), like
     * darktable's flip module. Refused while the photo's orientation is unknown.
     */
    fun transform(action: OrientationAction): EditOutcome {
        val field = ModuleLayouts.ORIENTATION
        if (!session.canEdit(field)) return session.set(field, read(field))
        val current = resolvedOrientation() ?: return EditOutcome.OUT_OF_RANGE
        val outcome = set(field.id, ImageOrientation.apply(action, current).toFloat())
        if (outcome == EditOutcome.APPLIED) {
            transformCrop(action)
            if (action == OrientationAction.ROTATE_CW || action == OrientationAction.ROTATE_CCW) cropFrameAspect = cropFrameAspect?.let { 1 / it }
        }
        return outcome
    }

    /**
     * crop.c `_crop_handle_flip`: an existing crop follows a rotate or flip, so it keeps the same part of the photo.
     * Desktop adds that crop history item with crop's current on/off state.
     */
    private fun transformCrop(action: OrientationAction) {
        val on = session.enabled(CROP_OPERATION) ?: return
        val params = CropGeometry.transform(CROP_EDGES.map(::read).toFloatArray(), action) ?: return
        CROP_EDGES.forEachIndexed { i, f -> session.set(f, params[i]) }
        session.setEnabled(CROP_OPERATION, on)
    }

    /** Returns the orientation to "auto": follow the photo's own orientation. */
    fun autoOrientation(): EditOutcome = set(ModuleLayouts.ORIENTATION.id, ImageOrientation.AUTO.toFloat())

    private fun read(f: ModuleLayouts.Field): Float = session.value(f) ?: f.neutral

    private fun guiState(): ColorCalibration.GuiState =
        ccState ?: ColorCalibration.guiState(::read).also { ccState = it }

    /** Whether color calibration's CAT adapts the white balance in the pending state. */
    val catActive: Boolean
        get() = session.canEdit(ModuleLayouts.CC_ADAPTATION) && ColorCalibration.catActive(
            session.enabled(ModuleLayouts.CC_ADAPTATION.operation) == true,
            Math.round(read(ModuleLayouts.CC_ADAPTATION)), Math.round(read(ModuleLayouts.CC_ILLUMINANT)),
        )

    private fun warnings(): List<String> {
        if (!session.canEdit(ModuleLayouts.WB_PRESET)) return emptyList()
        return ColorCalibration.warnings(
            catActive, session.enabled(ModuleLayouts.WB_PRESET.operation), Math.round(read(ModuleLayouts.WB_PRESET)),
            session.raw, ModuleLayouts.WHITE_BALANCE.map(::read),
        )
    }

    fun panels(): List<ModulePanel> {
        val pending = session.edits.map { it.operation to it.priority }.toSet()
        val cat = catActive
        val warnings = warnings()
        return MODULES.flatMap { m ->
            val mode = m.fields.firstOrNull { it.choices != null && it.page == null }?.let { Math.round(read(it)) }
            val page = page(m)
            // darktable's multiple instances each get their own card, right after the module's other instances
            val instances = session.instancePriorities(m.operation).ifEmpty { listOf(0) }
            instances.map { instance ->
                val panelId = if (instance == 0) m.id else m.id + "#" + instance
                // a labeled instance shows its multi_name, like darktable's module list does
                val label = session.labelOf(m.operation, instance)
                val title = if (label.isNotEmpty() && !label.startsWith("_builtin")) "${m.title} ($label)"
                    else if (instance == 0) m.title else m.title + " " + (instance + 1)
                val hueChroma = if (m.id == COLOR_CALIBRATION) ColorCalibration.hueChroma(::read, guiState()) else null
                val sliders = m.fields.map { f ->
                    val editable = session.canEdit(f, instance)
                    val value = when (f) {
                        ModuleLayouts.CC_HUE -> hueChroma!![0]
                        ModuleLayouts.CC_CHROMA -> hueChroma!![1]
                        else -> session.value(f, instance) ?: read(f)
                    }
                    val locked = (m.id == WHITE_BALANCE && cat) || (m.id == ASHIFT && ashiftInputAspect == null)
                    val visible = m.id != CROP && (f.mode == null || f.mode == mode) && (f.page == null || f.page == page) &&
                        f.shownWhen?.invoke(::read) != false &&
                        RawModules.visible(f, { session.value(it, instance) ?: read(it) }, imageOptions) &&
                        (m.id != HIGHLIGHTS || session.raw || f == ModuleLayouts.HIGHLIGHTS_MODE || f == ModuleLayouts.HIGHLIGHTS_CLIP)
                    SliderModel(f, value, editable && !locked, visible, hiddenChoices(f, instance), instance, sliderLabel(f))
                }
                val editable = m.fields.any { session.canEdit(it, instance) } || (m.id == LENS && lensSearchable) ||
                    (m.id == FILMIC && filmicSearchable)
                val notes = when {
                    !editable -> emptyList()
                    m.id == WHITE_BALANCE -> listOf(presetNote()) + (if (cat) listOf(ColorCalibration.NOTE_WB_LOCKED) else emptyList()) + warnings
                    m.id == COLOR_CALIBRATION -> warnings
                    m.id == COLOR_BALANCE_RGB -> listOf("Tap a value for precise numeric entry.")
                    m.id == ORIENTATION && resolvedOrientation() == null ->
                        listOf("This photo's own orientation could not be read, so it cannot be rotated or flipped while Auto is set.")
                    m.id == CROP && legacyClippingActive() -> listOf(NOTE_LEGACY_CLIPPING)
                    m.id == HIGHLIGHTS && !session.raw -> listOf(NOTE_HIGHLIGHTS_NON_RAW)
                    m.id == ASHIFT -> ashiftNotes()
                    m.id == LENS -> lensNotes()
                    m.id == RASTERFILE -> {
                        val file = session.stringValue(ModuleLayouts.RF_FILE, instance).orEmpty()
                        listOf(if (file.isEmpty()) "No raster file picked yet." else "File: $file")
                    }
                    m.id == RETOUCH -> listOf(retouchScalesNote(instance))
                    m.id == RAWPREPARE && imageOptions?.raw == false -> listOf(NOTE_RAWPREPARE_NOT_RAW)
                    m.id == DEMOSAIC && imageOptions?.demosaic == false -> listOf(NOTE_DEMOSAIC_NOT_RAW)
                    m.id == DEMOSAIC && sliders.any { it.field == ModuleLayouts.DM_CS_RADIUS && it.visible && it.value == 0f } ->
                        listOf(NOTE_CAPTURE_RADIUS_AUTO)
                    m.id == COLORIN -> profileFileNotes(listOf(ModuleLayouts.CI_PROFILE to ModuleLayouts.CI_FILENAME,
                        ModuleLayouts.CI_WORK to ModuleLayouts.CI_WORK_FILENAME), instance)
                    m.id == COLOROUT -> listOf(NOTE_COLOROUT) +
                        profileFileNotes(listOf(ModuleLayouts.CO_PROFILE to ModuleLayouts.CO_FILENAME), instance)
                    else -> emptyList()
                }
                ModulePanel(
                    panelId, title, sliders,
                    m.operation to instance in pending, session.enabled(m.operation, instance) ?: false,
                    notes, m.pages, page, instance = instance, editable = editable,
                    canTransform = m.id != ORIENTATION || resolvedOrientation() != null,
                    operation = m.operation, canStraighten = m.id == ASHIFT && canStraighten(),
                    structure = if (m.id == ASHIFT) perspectiveStructure?.method else null,
                    // desktop shows the wavelet graph only in the wavelet modes (box_wavelets), like the color mode combobox
                    canEditWaveletCurves = m.id == DENOISEPROFILE && editable &&
                        sliders.firstOrNull { it.field == ModuleLayouts.DN_WAVELET_COLOR_MODE }?.visible == true,
                    mask = if (EngineProtocol.MASKS_SUPPORTED) maskSummary(m.operation, instance) else null,
                    name = m.title,
                    instanceCount = instances.size,
                    switchable = !m.alwaysOn,
                )
            }
        }
    }

    private var orderCache: Triple<OpenedSidecar, Boolean, Map<String, Int>>? = null

    /**
     * The opened sidecar's pixelpipe positions of the app's operations (see [PipelineOrder]); [displayReferred]: the
     * photo's workflow, for a sidecar without an order. Parsed once per opened sidecar.
     */
    fun pipelineOrder(displayReferred: Boolean): Map<String, Int> {
        val opened = session.opened
        orderCache?.let { if (it.first === opened && it.second == displayReferred) return it.third }
        return PipelineOrder.of(opened.bytes, displayReferred).also { orderCache = Triple(opened, displayReferred, it) }
    }

    private fun presetNote(): String {
        val f = ModuleLayouts.WB_PRESET
        val value = Math.round(read(f))
        val index = f.values!!.indexOf(value)
        return "${f.label}: ${if (index >= 0) f.choices!![index] else "unknown"}"
    }

    private fun page(m: Module): String? = if (m.pages.isEmpty()) null else selectedPages[m.id] ?: m.pages.first()

    /** Selects a notebook tab without changing the module's parameters. */
    fun selectPage(panelId: String, page: String) {
        val module = moduleOf(panelId) ?: return
        if (module.id == COLOR_EQUALIZER) {
            // the "options" tab only exists while the node sliders are shown (desktop's middle-click toggle)
            if (page !in ColorEqualizerLayout.tabs(colorEqualizerSliders)) return
            if (page in ColorEqualizerLayout.CHANNELS) colorEqualizerChannel = page
        }
        if (page in module.pages) selectedPages[module.id] = page
    }

    /**
     * Color equalizer: desktop's "show sliders" (middle-click on the graph, conf `show_sliders`, off by default). Off:
     * the graph tabs show the options as a collapsible section; on: they show the 8 node sliders and options get a tab.
     */
    var colorEqualizerSliders: Boolean = false
        private set

    /** The color equalizer's channel: the last of the hue, saturation and brightness tabs (the options tab keeps it). */
    var colorEqualizerChannel: String = ColorEqualizerLayout.CHANNELS.first()
        private set

    /** Toggles [colorEqualizerSliders]; hiding them while on the options tab returns to the channel's tab. */
    fun toggleColorEqualizerSliders() {
        colorEqualizerSliders = !colorEqualizerSliders
        if (!colorEqualizerSliders && selectedPages[COLOR_EQUALIZER] == ColorEqualizerLayout.OPTIONS) {
            selectedPages[COLOR_EQUALIZER] = colorEqualizerChannel
        }
    }

    /**
     * Sets a control by field id; the value is kept inside the control's range. Changing a module's mode sets the
     * parameters it shares with the other mode to the new mode's defaults, as darktable's GUI does. Color
     * calibration's CAT controls also commit the x/y/temperature the desktop derives; a white balance coefficient
     * edit makes its preset "user defined" and is refused while the CAT is active.
     */
    /**
     * [set] for several fields of instance [priority] as one UI action (a graph reset); stops at the first outcome
     * other than [EditOutcome.APPLIED] and returns it. The caller rebuilds [panels] once afterwards.
     */
    fun setAll(values: List<Pair<String, Float>>, priority: Int = 0): EditOutcome {
        for ((fieldId, value) in values) {
            val outcome = set(fieldId, value, priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    fun set(fieldId: String, value: Float, priority: Int = 0): EditOutcome {
        val field = MODULES.flatMap { it.fields }.firstOrNull { it.id == fieldId } ?: return EditOutcome.NO_SUCH_INSTANCE
        val module = MODULES.first { field in it.fields }
        if (!value.isFinite()) return EditOutcome.OUT_OF_RANGE
        val choices = field.choices
        val target = when {
            field.floatChoices != null -> field.coerceFloatChoice(value).coerceIn(field.min, field.max)
            choices != null -> {
                val v = field.coerceChoice(value)
                if (v in field.unselectable || v in hiddenChoices(field, priority)) return EditOutcome.OUT_OF_RANGE
                v.toFloat()
            }
            else -> value.coerceIn(field.min, field.max)
        }
        if (module.id == WHITE_BALANCE) {
            if (catActive) return EditOutcome.OUT_OF_RANGE
            val outcome = session.set(field, target, priority)
            if (outcome == EditOutcome.APPLIED) session.set(ModuleLayouts.WB_PRESET, ModuleLayouts.WB_PRESET_USER.toFloat(), priority)
            return outcome
        }
        if (module.id == ASHIFT) return setAshift(field, target)
        if (module.id == LENS) {
            // the first lens edit marks the params as user-set, so desktop's gui_update keeps them
            // instead of re-running the EXIF/Lensfun autodetection over them
            val outcome = setPlain(module, field, target, priority)
            if (outcome == EditOutcome.APPLIED) session.set(ModuleLayouts.LENS_HAS_BEEN_SET, 1f, priority)
            return outcome
        }
        if (module.id == COLOR_HARMONIZER && field == ModuleLayouts.CH_RULE) return setColorHarmonizerRule(target)
        if (module.id == AGX) return editAgx(priority, field) { p -> val previous = p[field]; p[field] = target; AgxMath.changed(p, field, previous) }
        if (module.id == FILMIC) return editFilmic(priority, field) { p -> val previous = p[field]; p[field] = target; FilmicMath.changed(p, field, previous) }
        if (module.id == RGB_CURVE) return editRgbCurve(priority, field) { p -> rgbCurveChanged(p, field, target) }
        if (module.id == COLOR_CALIBRATION) {
            if (!session.canEdit(ModuleLayouts.CC_X)) return session.set(ModuleLayouts.CC_X, read(ModuleLayouts.CC_X))
            val state = guiState()
            val writes = ColorCalibration.writes(field, target, ::read, state)
            val first = writes.first()
            if (!first.first.derived) {
                val outcome = session.set(first.first, first.second)
                if (outcome != EditOutcome.APPLIED) return outcome
            }
            for ((f, v) in writes.drop(1)) {
                val outcome = session.set(f, v)
                if (outcome != EditOutcome.APPLIED) return outcome
            }
            return EditOutcome.APPLIED
        }
        if (module.id == RAWPREPARE) {
            // rawprepare.c gui_changed: a monochrome's first black level sets all, an sRaw's fourth follows the mean
            val writes = RawModules.rawprepareWrites(field, target, { session.value(it, priority) ?: read(it) }, imageOptions)
            for ((f, v) in writes) {
                val outcome = session.set(f, v, priority)
                if (outcome != EditOutcome.APPLIED) return outcome
            }
            return EditOutcome.APPLIED
        }
        RawModules.fileNameOf(field)?.let { fileName ->
            // _profile_changed: the profile's type and its (empty) file name, in one history item
            val params = session.paramsOf(module.operation, priority) ?: return session.set(field, target, priority)
            val changed = ModuleLayouts.writeString(fileName, ModuleLayouts.write(field, params, target), "")
            return session.setParams(module.operation, priority, changed)
        }
        return setPlain(module, field, target, priority)
    }

    /** A profile combobox set to an ICC file (desktop's color/in and color/out folders), which the app cannot offer. */
    private fun profileFileNotes(fields: List<Pair<ModuleLayouts.Field, ModuleLayouts.Field>>, instance: Int): List<String> =
        fields.mapNotNull { (type, file) ->
            if (session.value(type, instance)?.let { Math.round(it) } != ColorProfiles.FILE) return@mapNotNull null
            "${type.label}: ICC file \"${session.stringValue(file, instance).orEmpty()}\" (only available in darktable on the desktop)"
        }

    /**
     * The harmony rule combobox. Switching to "custom" seeds the node hues from the previous rule's geometry and
     * the node count, like colorharmonizer.c's gui_changed (`_init_custom_nodes_from_rule`), so the custom palette
     * starts where the named rule had its nodes. All writes coalesce into one edit of the instance.
     */
    private fun setColorHarmonizerRule(target: Float): EditOutcome {
        val rule = Math.round(target)
        val previous = session.value(ModuleLayouts.CH_RULE)?.let { Math.round(it) }
        val outcome = session.set(ModuleLayouts.CH_RULE, target)
        if (outcome == EditOutcome.APPLIED && rule == ColorHarmonizerMath.RULE_CUSTOM &&
            previous != null && previous != ColorHarmonizerMath.RULE_CUSTOM
        ) {
            val anchorUcs = ColorHarmonizerMath.rybToUcs(
                (session.value(ModuleLayouts.CH_ANCHOR) ?: ModuleLayouts.CH_ANCHOR.neutral) / 360f,
            )
            val nodes = ColorHarmonizerMath.harmonyNodes(previous, anchorUcs)
            for (i in 0 until ColorHarmonizerMath.MAX_NODES) {
                val nodeUcs = if (i < nodes.size) nodes[i] else nodes.last()
                if (session.set(ModuleLayouts.CH_CUSTOM_HUE[i], ColorHarmonizerMath.ucsToRyb(nodeUcs) * 360f) != EditOutcome.APPLIED) break
            }
            session.set(ModuleLayouts.CH_NUM_NODES, nodes.size.coerceIn(2, ColorHarmonizerMath.MAX_NODES).toFloat())
        }
        return outcome
    }

    /** The plain field write: an enum change also resets the fields it shares with the other modes to their defaults. */
    private fun setPlain(module: Module, field: ModuleLayouts.Field, target: Float, priority: Int = 0): EditOutcome {
        if (field.choices == null || field.floatChoices != null) return session.set(field, target, priority)
        val mode = Math.round(target)
        val previous = session.value(field, priority)?.let { Math.round(it) }
        val outcome = session.set(field, target, priority)
        if (outcome != EditOutcome.APPLIED || previous == mode) return outcome
        module.fields.filter { f -> f.mode == mode && module.fields.any { it.mode != null && it.mode != mode && it.offset == f.offset } }
            .forEach { session.set(it, it.neutral) }
        return outcome
    }

    /** Switches a module instance on or off (the on/off button of a darktable module). */
    fun setModuleOn(panelId: String, on: Boolean): EditOutcome {
        val module = moduleOf(panelId) ?: return EditOutcome.NO_SUCH_INSTANCE
        if (module.alwaysOn) return EditOutcome.OUT_OF_RANGE
        val outcome = session.setEnabled(module.operation, on, instanceOf(panelId))
        if (outcome == EditOutcome.APPLIED && on && module.id == CROP) {
            val (d, n) = cropRatio()
            if (storedCropRatio() != (d to n)) return writeCropRatio(d, n)
        }
        if (module.id == ASHIFT) refreshFrameAspect()
        return outcome
    }

    /**
     * Width / height of rotate and perspective's input (the photo before orientation), learned from previews; constant
     * for a photo. `null` until a preview is known; ashift's controls stay locked until then, as automatic cropping
     * needs it.
     */
    var ashiftInputAspect: Double? = null
        private set

    /** A message for the user that is not tied to an outcome ("automatic cropping failed"); read once by [takeNotice]. */
    private var notice: String? = null

    fun takeNotice(): String? = notice.also { notice = null }

    /** The pending ashift params the geometry needs, with `commit_params`' lens model. */
    fun ashiftParams(): AshiftGeometry.Params {
        val (f, o, a) = AshiftGeometry.lensModel(
            Math.round(read(ModuleLayouts.ASHIFT_MODE)), read(ModuleLayouts.ASHIFT_F_LENGTH),
            read(ModuleLayouts.ASHIFT_CROP_FACTOR), read(ModuleLayouts.ASHIFT_ORTHOCORR), read(ModuleLayouts.ASHIFT_ASPECT),
        )
        return AshiftGeometry.Params(
            read(ModuleLayouts.ASHIFT_ROTATION), read(ModuleLayouts.ASHIFT_LENSSHIFT_V), read(ModuleLayouts.ASHIFT_LENSSHIFT_H),
            read(ModuleLayouts.ASHIFT_SHEAR), read(ModuleLayouts.ASHIFT_CL), read(ModuleLayouts.ASHIFT_CR),
            read(ModuleLayouts.ASHIFT_CT), read(ModuleLayouts.ASHIFT_CB), f, o, a,
        )
    }

    /** The ashift params the preview is rendered with; `null` while the module is off. */
    fun renderedAshift(): AshiftGeometry.Params? =
        if (session.enabled(ASHIFT_OPERATION) == true) ashiftParams() else null

    /**
     * A rotate and perspective control. Like desktop's `gui_changed`, every change runs automatic cropping (`do_crop`)
     * and writes its margins; when the fit fails the margins are reset, cropping is switched off and [takeNotice]
     * reports "automatic cropping failed".
     */
    private fun setAshift(field: ModuleLayouts.Field, target: Float): EditOutcome {
        if (!session.canEdit(field)) return session.set(field, target)
        if (ashiftInputAspect == null) return EditOutcome.OUT_OF_RANGE
        val outcome = session.set(field, target)
        if (outcome != EditOutcome.APPLIED) return outcome
        recropAshift()
        return EditOutcome.APPLIED
    }

    /**
     * `do_crop` + `_commit_crop_box` after an ashift change: the automatic cropping margins for the pending params;
     * a failing fit switches cropping off with full margins and [takeNotice] reports it.
     */
    private fun recropAshift() {
        val input = ashiftInputAspect ?: return
        val (w, h) = AshiftGeometry.fitFrame(input)
        val margins = AshiftGeometry.autoCrop(ashiftParams(), Math.round(read(ModuleLayouts.ASHIFT_CROPMODE)), w, h)
        if (margins == null) {
            session.set(ModuleLayouts.ASHIFT_CROPMODE, ModuleLayouts.ASHIFT_CROP_OFF.toFloat())
            notice = NOTE_AUTOCROP_FAILED
        }
        val m = margins ?: AshiftGeometry.Margins.FULL
        session.set(ModuleLayouts.ASHIFT_CL, m.cl)
        session.set(ModuleLayouts.ASHIFT_CR, m.cr)
        session.set(ModuleLayouts.ASHIFT_CT, m.ct)
        session.set(ModuleLayouts.ASHIFT_CB, m.cb)
        refreshFrameAspect()
    }

    /**
     * desktop's `reload_defaults` names the lens shift sliders after the screen direction: on a photo shown turned by
     * 90 degrees "vertical" lens shift acts horizontally, so the labels swap.
     */
    private fun sliderLabel(f: ModuleLayouts.Field): String {
        val flipped = (resolvedOrientation() ?: 0) and ImageOrientation.SWAP_XY != 0
        return when {
            !flipped -> f.label
            f == ModuleLayouts.ASHIFT_LENSSHIFT_V -> ModuleLayouts.ASHIFT_LENSSHIFT_H.label
            f == ModuleLayouts.ASHIFT_LENSSHIFT_H -> ModuleLayouts.ASHIFT_LENSSHIFT_V.label
            else -> f.label
        }
    }

    /** Crop's frame derived from the known input aspect after an ashift change, before the next preview shows it. */
    private fun refreshFrameAspect() {
        val input = ashiftInputAspect ?: return
        val o = resolvedOrientation() ?: return
        val out = renderedAshift()?.let { AshiftGeometry.outputAspect(it, input) } ?: input
        cropFrameAspect = if (o and ImageOrientation.SWAP_XY != 0) 1 / out else out
    }

    /** The lens card's read-only lines: the camera and lens strings of the existing instance, if any. */
    private fun lensNotes(): List<String> {
        val camera = session.stringValue(ModuleLayouts.LENS_CAMERA) ?: return emptyList()
        val notes = ArrayList<String>()
        if (camera.isNotEmpty()) notes += "Camera: $camera"
        val lens = session.stringValue(ModuleLayouts.LENS_LENS) ?: ""
        if (lens.isNotEmpty()) notes += "Lens: $lens"
        return notes
    }

    private fun ashiftNotes(): List<String> {
        val notes = ArrayList<String>()
        if (ashiftInputAspect == null) notes += NOTE_ASHIFT_WAITING
        else if (resolvedOrientation() == null) notes += NOTE_ASHIFT_NO_ORIENTATION
        return notes
    }

    private fun canStraighten(): Boolean =
        session.canEdit(ModuleLayouts.ASHIFT_ROTATION) && ashiftInputAspect != null && resolvedOrientation() != null

    /** Whether the perspective editor and the card's structure buttons work (the same needs as straightening). */
    fun canEditPerspective(): Boolean = canStraighten()

    /** Opens the straightening editor; `null` while ashift cannot be edited or the image's geometry is unknown. */
    fun openRotateEditor(): RotateEditor? {
        if (!canStraighten()) return null
        return RotateEditor(read(ModuleLayouts.ASHIFT_ROTATION), resolvedOrientation()!!)
    }

    /** The straightening editor's image: crop off and, while ashift is on, its rotation at 0 without margins. */
    private fun straightenParams(): AshiftGeometry.Params? =
        renderedAshift()?.copy(rotation = 0f, cl = 0f, cr = 1f, ct = 0f, cb = 1f)

    /** The edits the straightening editor's image is rendered with (see [straightenParams]). */
    fun rotateEditorEdits(): List<SidecarEdit> {
        val edits = uncroppedEdits()
        if (straightenParams() == null) return edits
        val fields = ModuleLayouts.ALL.filter { it.operation == ASHIFT_OPERATION }
        var params = fields.fold(ModuleLayouts.defaultParams(ASHIFT_OPERATION, session.raw)!!) { p, f -> ModuleLayouts.write(f, p, read(f)) }
        params = ModuleLayouts.write(ModuleLayouts.ASHIFT_ROTATION, params, 0f)
        for ((f, v) in ModuleLayouts.ASHIFT_MARGINS.zip(listOf(0f, 1f, 0f, 1f))) params = ModuleLayouts.write(f, params, v)
        return edits.filter { it.operation != ASHIFT_OPERATION } + SidecarEdit(ASHIFT_OPERATION, params, 0, enabled = true)
    }

    /** The key of [rotateEditorEdits]' render, for [cropRendered]. */
    fun rotateEditorKey(): CropFrameKey = CropFrameKey(resolvedOrientation(), CropBox.FULL, straightenParams())

    /**
     * The editor's check button with the new rotation [rotation] (`null`: no usable line, nothing changes). The rotation
     * runs automatic cropping like the slider, and the module is switched on.
     */
    fun acceptRotateEditor(rotation: Float?): EditOutcome {
        if (rotation == null) return EditOutcome.APPLIED
        val outcome = set(ModuleLayouts.ASHIFT_ROTATION.id, rotation)
        if (outcome != EditOutcome.APPLIED) return outcome
        val on = session.setEnabled(ASHIFT_OPERATION, true)
        refreshFrameAspect()
        return on
    }

    /**
     * The perspective structure kept between editor sessions and used by the card's fit buttons (desktop keeps its
     * `g->lines` while the module has focus); `null` until the perspective editor made one or restored one from the
     * params' saved lines ([AshiftSavedLines]).
     */
    var perspectiveStructure: PerspectiveStructure? = null
        private set

    /** ashift's input for the perspective editor: crop off and, while ashift is on, ashift neutral (it passes through). */
    private fun perspectiveInputParams(): AshiftGeometry.Params? =
        renderedAshift()?.copy(rotation = 0f, lensShiftV = 0f, lensShiftH = 0f, shear = 0f, cl = 0f, cr = 1f, ct = 0f, cb = 1f)

    /** The edits the perspective editor's image is rendered with (see [perspectiveInputParams]). */
    fun perspectiveEditorEdits(): List<SidecarEdit> {
        val edits = uncroppedEdits()
        if (perspectiveInputParams() == null) return edits
        val fields = ModuleLayouts.ALL.filter { it.operation == ASHIFT_OPERATION }
        var params = fields.fold(ModuleLayouts.defaultParams(ASHIFT_OPERATION, session.raw)!!) { p, f -> ModuleLayouts.write(f, p, read(f)) }
        val neutral = listOf(
            ModuleLayouts.ASHIFT_ROTATION, ModuleLayouts.ASHIFT_LENSSHIFT_V, ModuleLayouts.ASHIFT_LENSSHIFT_H, ModuleLayouts.ASHIFT_SHEAR,
        )
        for (f in neutral) params = ModuleLayouts.write(f, params, 0f)
        for ((f, v) in ModuleLayouts.ASHIFT_MARGINS.zip(listOf(0f, 1f, 0f, 1f))) params = ModuleLayouts.write(f, params, v)
        return edits.filter { it.operation != ASHIFT_OPERATION } + SidecarEdit(ASHIFT_OPERATION, params, 0, enabled = true)
    }

    /** The key of [perspectiveEditorEdits]' render, for [cropRendered]. */
    fun perspectiveEditorKey(): CropFrameKey = CropFrameKey(resolvedOrientation(), CropBox.FULL, perspectiveInputParams())

    /**
     * The perspective editor on a rendered [bitmapWidth] x [bitmapHeight] image of [perspectiveEditorEdits] (shown
     * after orientation), with structure [method]; the remembered structure is reused when its method matches.
     * `null` while ashift cannot be edited.
     */
    fun openPerspectiveEditor(method: PerspectiveEditor.Method, bitmapWidth: Int, bitmapHeight: Int): PerspectiveEditor? {
        if (!canStraighten() || bitmapWidth < 4 || bitmapHeight < 4) return null
        val o = resolvedOrientation()!!
        val swap = o and ImageOrientation.SWAP_XY != 0
        return PerspectiveEditor(
            o, if (swap) bitmapHeight else bitmapWidth, if (swap) bitmapWidth else bitmapHeight, ashiftParams(),
            Math.round(read(ModuleLayouts.ASHIFT_CROPMODE)), method, perspectiveStructure,
        )
    }

    /**
     * The perspective editor's check button: its structure is remembered and, when a fit changed them, the rotation,
     * lens shifts and shear become one edit with automatic cropping, and the module is switched on. [saved] are the
     * editor's drawn lines or quad in the params' stored reference (dd_host_ashift_points): desktop writes them into
     * `last_drawn_lines` / `last_quad_lines` on every change (ashift.c `_draw_save_lines_to_params`, which also switches
     * the module on), so they join the same edit.
     */
    fun acceptPerspectiveEditor(editor: PerspectiveEditor, saved: FloatArray? = null): EditOutcome {
        perspectiveStructure = editor.structure()
        if (editor.changed) {
            val p = editor.params
            val outcome = applyPerspective(p.rotation, p.lensShiftV, p.lensShiftH, p.shear)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        if (saved == null) return EditOutcome.APPLIED
        val params = session.paramsOf(ASHIFT_OPERATION, 0) ?: return EditOutcome.NO_SUCH_INSTANCE
        val outcome = session.setParams(ASHIFT_OPERATION, 0, AshiftSavedLines.write(params, editor.method, saved))
        if (outcome != EditOutcome.APPLIED) return outcome
        return session.setEnabled(ASHIFT_OPERATION, true)
    }

    /** The saved structure of [method] in the current ashift params (points in the stored reference), or null. */
    fun savedPerspectivePoints(method: PerspectiveEditor.Method): FloatArray? =
        session.paramsOf(ASHIFT_OPERATION, 0)?.let { AshiftSavedLines.stored(it, method) }

    /** Remembers a structure restored from the params, for the card's fit buttons, like an accepted editor's. */
    fun restoredPerspective(structure: PerspectiveStructure) {
        perspectiveStructure = structure
    }

    /**
     * One of the card's fit buttons ([dir], e.g. [AshiftFit.VERTICALLY]) on the remembered structure, like desktop's
     * `do_fit`. A failing fit changes nothing and [takeNotice] tells why.
     */
    fun fitPerspective(dir: Int): EditOutcome {
        val s = perspectiveStructure ?: return EditOutcome.OUT_OF_RANGE
        if (!canStraighten()) return EditOutcome.OUT_OF_RANGE
        val flipped = resolvedOrientation()!! and ImageOrientation.SWAP_XY != 0
        return when (val r = AshiftFit.fit(ashiftParams(), s.lines, s.width, s.height, dir, flipped)) {
            is AshiftFit.Result.Success -> applyPerspective(r.rotation, r.lensShiftV, r.lensShiftH, r.shear)
            AshiftFit.Result.NotEnoughLines -> EditOutcome.APPLIED.also { notice = NOTE_FIT_NOT_ENOUGH_LINES }
            else -> EditOutcome.APPLIED.also { notice = NOTE_FIT_FAILED }
        }
    }

    private fun applyPerspective(rotation: Float, lensShiftV: Float, lensShiftH: Float, shear: Float): EditOutcome {
        val values = listOf(
            ModuleLayouts.ASHIFT_ROTATION to rotation, ModuleLayouts.ASHIFT_LENSSHIFT_V to lensShiftV,
            ModuleLayouts.ASHIFT_LENSSHIFT_H to lensShiftH, ModuleLayouts.ASHIFT_SHEAR to shear,
        )
        for ((f, v) in values) {
            val outcome = session.set(f, v.coerceIn(f.min, f.max))
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        val on = session.setEnabled(ASHIFT_OPERATION, true)
        recropAshift()
        return on
    }

    /**
     * Width / height of crop's uncropped input in pixels, from the last preview ([CropGeometry.frameAspect]); needed
     * for the "original image" and fixed ratios. `null` until a preview is known.
     */
    var cropFrameAspect: Double? = null

    /** What a preview render's frame depends on; taken when the render starts and passed to [cropRendered]. */
    fun cropFrameKey(): CropFrameKey = CropFrameKey(resolvedOrientation(), renderedCropBox(), renderedAshift())

    /**
     * Learns [cropFrameAspect] from a finished preview of [width] x [height] pixels whose render started at [key]; a
     * render that was overtaken by a rotation or a crop change is ignored.
     */
    fun cropRendered(key: CropFrameKey, width: Int, height: Int) {
        learnAshiftInput(key, width, height)
        if (key != cropFrameKey()) return
        CropGeometry.frameAspect(width, height, key.box)?.let { cropFrameAspect = it }
    }

    /**
     * Learns [ashiftInputAspect] from any finished render: its frame, un-rotated by the key's orientation and mapped back
     * through its ashift params. A render without ashift (or with neutral params) measures it directly and wins over
     * the inverse mapping's estimate.
     */
    private fun learnAshiftInput(key: CropFrameKey, width: Int, height: Int) {
        val o = key.orientation ?: return
        val direct = key.ashift == null || AshiftGeometry.isNeutral(key.ashift)
        if (!direct && ashiftInputAspect != null) return
        val frame = CropGeometry.frameAspect(width, height, key.box) ?: return
        val out = if (o and ImageOrientation.SWAP_XY != 0) 1 / frame else frame
        val input = if (direct) out else AshiftGeometry.inputAspect(key.ashift!!, out) ?: return
        ashiftInputAspect = input
    }

    /** The crop box of the pending params (what the pipeline crops to while the module is on). */
    fun cropBox(): CropBox = CROP_EDGES.map(::read).let { CropBox.fromParams(it[0], it[1], it[2], it[3]) }

    /** The box the preview is rendered with: the crop box while crop is on, otherwise the whole image. */
    fun renderedCropBox(): CropBox = if (session.enabled(CROP_OPERATION) == true) cropBox() else CropBox.FULL

    /**
     * The pending edits with crop switched off, for the full-screen editor's view of the whole image; the pending edits
     * themselves when crop is already off.
     */
    fun uncroppedEdits(): List<SidecarEdit> {
        val edits = session.edits
        if (session.enabled(CROP_OPERATION) != true) return edits
        val params = ModuleLayouts.CROP.fold(ModuleLayouts.defaultParams(CROP_OPERATION)!!) { p, f -> ModuleLayouts.write(f, p, read(f)) }
        return edits.filter { it.operation != CROP_OPERATION } + SidecarEdit(CROP_OPERATION, params, 0, enabled = false)
    }

    private fun storedCropRatio(): Pair<Int, Int> =
        Math.round(read(ModuleLayouts.CROP_RATIO_D)) to Math.round(read(ModuleLayouts.CROP_RATIO_N))

    /** The pending ratio d:n; darktable's "last GUI choice" (-1/-1) is the original image, the app's fixed choice. */
    private fun cropRatio(): Pair<Int, Int> = storedCropRatio().let { if (it == (-1 to -1)) 1 to 0 else it }

    private fun writeCropRatio(d: Int, n: Int): EditOutcome {
        val outcome = session.set(ModuleLayouts.CROP_RATIO_D, d.toFloat())
        if (outcome != EditOutcome.APPLIED) return outcome
        return session.set(ModuleLayouts.CROP_RATIO_N, n.toFloat())
    }

    /** What the crop card shows. */
    fun cropState(): CropState {
        val (d, n) = cropRatio()
        val box = cropBox()
        return CropState(
            box, CropGeometry.aspectIndex(d, n), d < 0,
            CropGeometry.Edge.values().associateWith { CropGeometry.margin(box, it) },
            session.canEdit(ModuleLayouts.CROP_LEFT) && cropFrameAspect != null,
        )
    }

    /** Writes [box] and ratio [d]:[n] as crop params (clamped like `_commit_box`). */
    private fun commitCrop(box: CropBox, d: Int, n: Int): EditOutcome {
        val params = CropGeometry.toParams(box)
        for ((i, f) in CROP_EDGES.withIndex()) {
            val outcome = session.set(f, params[i])
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return writeCropRatio(d, n)
    }

    private inline fun editCrop(change: (CropBox, Int, Int, Double) -> Triple<CropBox, Int, Int>): EditOutcome {
        if (!session.canEdit(ModuleLayouts.CROP_LEFT)) return session.set(ModuleLayouts.CROP_LEFT, read(ModuleLayouts.CROP_LEFT))
        val frame = cropFrameAspect ?: return EditOutcome.OUT_OF_RANGE
        val (d, n) = cropRatio()
        val (box, nd, nn) = change(cropBox(), d, n, frame)
        return commitCrop(box, nd, nn)
    }

    /** The aspect dropdown: selects preset [index] of [CropGeometry.ASPECTS] (landscape) and fits the box to it. */
    fun setCropAspect(index: Int): EditOutcome {
        if (index !in CropGeometry.ASPECTS.indices) return EditOutcome.OUT_OF_RANGE
        return editCrop { box, d, n, frame ->
            CropEditor(box, d, n, frame).run { setAspect(index); Triple(this.box, this.d, this.n) }
        }
    }

    /** The portrait/landscape toggle next to the dropdown. */
    fun toggleCropPortrait(): EditOutcome = editCrop { box, d, n, frame ->
        CropEditor(box, d, n, frame).run { togglePortrait(); Triple(this.box, this.d, this.n) }
    }

    /** A margin slider: [edge]'s distance from the image border, 0..1 (desktop shows it in percent). */
    fun setCropMargin(edge: CropGeometry.Edge, margin: Float): EditOutcome {
        if (!margin.isFinite()) return EditOutcome.OUT_OF_RANGE
        return editCrop { box, d, n, frame -> Triple(CropGeometry.setMargin(box, edge, margin, d, n, frame), d, n) }
    }

    /** Opens the full-screen editor on the pending crop; `null` while crop cannot be edited or the frame is unknown. */
    fun openCropEditor(): CropEditor? {
        if (!session.canEdit(ModuleLayouts.CROP_LEFT)) return null
        val frame = cropFrameAspect ?: return null
        val (d, n) = cropRatio()
        return CropEditor(cropBox(), d, n, frame)
    }

    /** The editor's check button: one crop edit with its box and ratio, and the module switched on. */
    fun acceptCropEditor(editor: CropEditor): EditOutcome {
        val outcome = commitCrop(editor.box, editor.d, editor.n)
        if (outcome != EditOutcome.APPLIED) return outcome
        return session.setEnabled(CROP_OPERATION, true)
    }

    // ---- masks (Roadmap_mask.md M3) ------------------------------------------------------

    /**
     * The mask state of one instance, pending edit first: a pending blend/forms pair wins over the
     * opened sidecar, so the card and the editor show what the preview renders. `null` when the
     * instance has no active history item.
     */
    private fun maskStateOf(operation: String, priority: Int): MaskState? {
        val pending = session.pendingEdit(operation, priority)
        if (pending != null && (pending.blend != null || pending.masks != null)) {
            val blend = pending.blend?.let { BlendParams.parse(it) }
            val forms = pending.masks ?: session.effectiveForms()
            val group = blend?.let { b -> forms.firstOrNull { it.formid == b.maskId && it.shape == MaskType.GROUP } }
            val children = group?.points.orEmpty().filterIsInstance<GroupPoint>()
                .map { droidtable.storage.GroupChild(it, forms.firstOrNull { f -> f.formid == it.formId }) }
            return MaskState(blend, group, children)
        }
        session.maskState(operation, priority)?.let { state ->
            // an in-history instance without a blendop row (no mask added yet) starts its mask from the
            // module's default blend, so the card shows the mask button and the editor opens with a valid blend
            return if (state.blend != null) state
            else MaskState(BlendParams.parse(session.defaultBlend(operation)), null, emptyList())
        }
        // a module switched on in this session that the opened history lacks (the turn-on case; a pending
        // edit of an absent instance exists only while it is on) starts its mask from the default blend and
        // no forms — the save appends it as a new history item
        if (pending != null && priority == 0 && ModuleLayouts.canAddAbsent(operation)) {
            return MaskState(BlendParams.parse(session.defaultBlend(operation)), null, emptyList())
        }
        // an instance added in this session (the card's "+") likewise: it is masked before any save
        if (session.isNewInstance(operation, priority)) {
            return MaskState(BlendParams.parse(session.defaultBlend(operation)), null, emptyList())
        }
        return null
    }

    /**
     * The card's mask summary; `null` when the module cannot carry a mask (not in [blendingOps]) and has
     * neither an active instance in the opened history nor a pending turn-on, so the "Masks" button stays hidden.
     */
    fun maskSummary(operation: String, priority: Int): MaskSummary? {
        if (operation in ModuleLayouts.DEPRECATED_OPERATIONS) return null
        // retouch sets IOP_FLAGS_NO_MASKS: the card gets the dedicated retouch editor, not the generic mask button
        if (operation == RETOUCH) return null
        if (operation !in blendingOps) return null
        val state = maskStateOf(operation, priority) ?: return null
        // an instance without a blend blob in the opened history cannot take a mask edit (setMask: NO_SUCH_INSTANCE)
        if (state.blend == null) return null
        val pending = session.pendingEdit(operation, priority)
        // a new instance always carries its (default or copied) blend as a pending edit: only its mask state counts
        val edited = pending != null && (pending.blend != null || pending.masks != null) && !session.isNewInstance(operation, priority)
        return MaskSummary(state.drawn, state.parametric, state.children.size, edited, state.raster)
    }

    /**
     * Opens the full-screen mask editor on the card's instance; `null` while the module cannot be
     * masked or the engine lacks the mask capability. The panel id carries the instance as
     * `operation#priority`; a panel id of a missing module (no [moduleOf]) is read the same way.
     */
    fun openMaskEditor(panelId: String): MaskEditor? {
        return openMaskEditorForOperation(operationOf(panelId), instanceOf(panelId))
    }

    /**
     * Opens the full-screen mask editor on one instance's pending (or opened) mask state — also for a
     * module the app cannot edit yet (a missing-module header, which has no [ModulePanel]); `null`
     * while the operation cannot be masked or the engine lacks the mask capability.
     */
    fun openMaskEditorForOperation(operation: String, priority: Int): MaskEditor? {
        if (operation in ModuleLayouts.DEPRECATED_OPERATIONS) return null
        if (operation !in blendingOps || !EngineProtocol.MASKS_SUPPORTED) return null
        val state = maskStateOf(operation, priority) ?: return null
        val pending = session.pendingEdit(operation, priority)
        val blendBytes = pending?.blend ?: state.blend?.toByteArray() ?: return null
        // the editor holds the image's complete form list (the accept replaces the whole set, which darktable's
        // masks history snapshots for every item), so an instance without forms of its own — a turned-on module or a
        // new instance — starts from the effective set too; its default blend (mask_id 0) selects no group
        val forms = pending?.masks ?: session.effectiveForms()
        return MaskEditor(operation, priority, blendBytes, forms)
    }

    /**
     * Opens the "Edit graduated density" view's state on the card's instance (its rotation/offset/hardness, pending
     * edit first); `null` when the panel is not an editable graduated density instance. The line is placed once the
     * engine's module geometry set the editor's frame (DarkroomViewModel.openGraduatedndEditor).
     */
    fun openGraduatedndEditor(panelId: String): GraduatedndEditor? {
        val module = moduleOf(panelId) ?: return null
        if (module.id != GRADUATEDND) return null
        val instance = instanceOf(panelId)
        if (!session.canEdit(ModuleLayouts.GD_DENSITY, instance)) return null
        fun rd(f: ModuleLayouts.Field) = session.value(f, instance) ?: f.neutral
        val params = GraduatedndGeometry.Params(rd(ModuleLayouts.GD_ROTATION), rd(ModuleLayouts.GD_OFFSET), rd(ModuleLayouts.GD_HARDNESS))
        return GraduatedndEditor(GRADUATEDND, instance, params, ModuleLayouts.GD_OFFSET.min, ModuleLayouts.GD_OFFSET.max)
    }

    /**
     * The edits the graduated density view's preview button renders: the pending edits with the instance's current
     * line (rotation/offset/hardness from [editor]) in place of its pending edit — nothing is applied to the session.
     */
    fun graduatedndPreviewEdits(editor: GraduatedndEditor): List<SidecarEdit> {
        val p = editor.params()
        val preview = session.paramsPreviewEdit(
            GRADUATEDND, editor.priority,
            listOf(ModuleLayouts.GD_ROTATION to p.rotation, ModuleLayouts.GD_OFFSET to p.offset, ModuleLayouts.GD_HARDNESS to p.hardness),
        )
        return session.edits.filter { it.operation != GRADUATEDND || it.priority != editor.priority } + listOfNotNull(preview)
    }

    /**
     * The graduated density view's check button: the line's rotation, offset and hardness as ordinary field edits of
     * the instance (desktop's button_released: p->rotation, p->offset, one history item), only the ones that changed.
     */
    fun acceptGraduatedndEditor(editor: GraduatedndEditor): EditOutcome {
        if (!session.canEdit(ModuleLayouts.GD_DENSITY, editor.priority)) return EditOutcome.NO_SUCH_INSTANCE
        if (!editor.changed()) return EditOutcome.APPLIED
        val p = editor.params()
        val i = editor.initial
        for ((field, value, before) in listOf(
            Triple(ModuleLayouts.GD_ROTATION, p.rotation, i.rotation),
            Triple(ModuleLayouts.GD_OFFSET, p.offset, i.offset),
            Triple(ModuleLayouts.GD_HARDNESS, p.hardness, i.hardness),
        )) {
            if (abs(value - before) <= 1e-3f) continue
            val outcome = session.set(field, value, editor.priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /**
     * The editor's check button: one mask edit (blend + complete form list) through the edit session. A
     * raster/parametric-only change on an instance without drawn forms is a plain blend edit (no form rows),
     * like desktop's dt_dev_add_history_item for the raster combo and the mode radio.
     */
    fun acceptMaskEditor(editor: MaskEditor): EditOutcome {
        val masks = if (editor.group != null || editor.drawnTouched) editor.forms() else null
        return session.setMask(editor.operation, editor.priority, editor.blendBytes(), masks)
    }

    // ---- AgX (agx.c's GUI cascades, see AgxMath) ------------------------------------------------

    /** The AgX instance's pending params as the GUI sees them; `null` for any other card. */
    fun agxParams(panelId: String): AgxParams? {
        if (moduleOf(panelId)?.id != AGX) return null
        val instance = instanceOf(panelId)
        return AgxParams.read { f -> session.value(f, instance) ?: f.neutral }
    }

    /**
     * Applies [change] to the instance's params and writes every field it changed, the [first] field first (its
     * outcome tells whether the instance can be edited); all writes coalesce into the instance's one edit.
     */
    private fun editAgx(priority: Int, first: ModuleLayouts.Field?, change: (AgxParams) -> Unit): EditOutcome {
        val before = AgxParams.read { f -> session.value(f, priority) ?: f.neutral }
        val after = before.copy().also(change)
        val fields = listOfNotNull(first) + ModuleLayouts.AGX.filter { it != first && after[it] != before[it] }
        if (fields.isEmpty()) return session.set(ModuleLayouts.AGX_WHITE, before[ModuleLayouts.AGX_WHITE], priority)
        for (f in fields) {
            val outcome = session.set(f, after[f], priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /** The "reset primaries" menu of the primaries tab. */
    fun agxResetPrimaries(panelId: String, preset: AgxMath.PrimariesPreset): EditOutcome =
        editAgx(instanceOf(panelId), null) { AgxMath.resetPrimaries(it, preset) }

    /** "set from above": the after-tone-mapping controls completely reverse the ones before it. */
    fun agxSetFromAbove(panelId: String): EditOutcome = editAgx(instanceOf(panelId), null) { AgxMath.setFromAbove(it) }

    /** A picker's measurement (dd_host_agx_pick values) applied like agx.c's color_picker_apply. */
    fun agxApplyPick(panelId: String, which: AgxMath.Picker, minimum: Float, maximum: Float, luminance: Float): EditOutcome =
        editAgx(instanceOf(panelId), null) { AgxMath.applyPick(it, which, minimum, maximum, luminance) }

    /** "read exposure": the exposure range from the exposure module's effective [exposure] (EV). */
    fun agxReadExposure(panelId: String, exposure: Float): EditOutcome =
        editAgx(instanceOf(panelId), null) { AgxMath.readExposure(it, exposure) }

    /**
     * One of desktop's presets ([ModulePresets]) on the generic card of [panelId]: every field of the module whose
     * value differs from [params] is set in one batch, so the preview renders once. The first edit switches the
     * module on; a preset equal to the current params adds no edit.
     */
    fun applyPreset(panelId: String, params: ByteArray): EditOutcome {
        val module = MODULES.firstOrNull { it.id == panelId.substringBefore('#') } ?: return EditOutcome.NO_SUCH_INSTANCE
        val priority = instanceOf(panelId)
        val fields = ModuleLayouts.ALL.filter { it.operation == module.operation && it.size == params.size && !it.derived && !it.string }
        for (f in fields) {
            val value = ModuleLayouts.read(f, params)
            if (session.value(f, priority) == value) continue
            val outcome = session.set(f, value, priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /** The contrast equalizer params of [panelId] (the module defaults while the instance does not exist). */
    fun atrousParams(panelId: String): AtrousParams {
        val priority = instanceOf(panelId)
        return AtrousParams.read { f -> session.value(f, priority) ?: f.neutral }
    }

    /**
     * One finished gesture of the contrast equalizer graph (a brush drag, an x knot move, a double-tap reset, a
     * preset): the fields that differ from the instance are set together, so the preview renders once. Unchanged
     * params (a plain tap) add no edit.
     */
    fun setAtrous(panelId: String, after: AtrousParams): EditOutcome {
        val priority = instanceOf(panelId)
        for ((f, v) in after.changes(atrousParams(panelId))) {
            val outcome = session.set(f, v, priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    // ---- filmic rgb (filmicrgb.c's GUI cascades, see FilmicMath) --------------------------------

    /** The filmic rgb instance's pending params as the GUI sees them; 
ull for any other card. */
    fun filmicParams(panelId: String): FilmicParams? {
        if (moduleOf(panelId)?.id != FILMIC) return null
        val instance = instanceOf(panelId)
        return FilmicParams.read { f -> session.value(f, instance) ?: f.neutral }
    }

    /** Like [editAgx]: [change] on the instance's params, every changed field written, [first] first; one coalesced edit. */
    private fun editFilmic(priority: Int, first: ModuleLayouts.Field?, change: (FilmicParams) -> Unit): EditOutcome {
        val before = FilmicParams.read { f -> session.value(f, priority) ?: f.neutral }
        val after = before.copy().also(change)
        val fields = listOfNotNull(first) + ModuleLayouts.FILMIC.filter { it != first && after[it] != before[it] }
        if (fields.isEmpty()) return session.set(ModuleLayouts.FM_WHITE_SOURCE, before[ModuleLayouts.FM_WHITE_SOURCE], priority)
        for (f in fields) {
            val outcome = session.set(f, after[f], priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /** A filmic picker's measurement (dd_host_pick_stats values) applied like filmicrgb.c's color_picker_apply. */
    fun filmicApplyPick(panelId: String, which: FilmicMath.Picker, stats: FloatArray): EditOutcome =
        editFilmic(instanceOf(panelId), null) { FilmicMath.applyPick(it, which, stats) }

    // ---- rgb curve and rgb levels (rgbcurve.c / rgblevels.c GUI, see RgbCurveEditor / RgbLevelsEditor) ----------

    /** The rgb curve params of [panelId] (the module defaults while the instance does not exist). */
    fun rgbCurveParams(panelId: String): RgbCurveParams {
        val priority = instanceOf(panelId)
        return RgbCurveParams.read { f -> session.value(f, priority) ?: f.neutral }
    }

    /** Like [editAgx]: [change] on the instance's rgb curve params, every changed field written, [first] first. */
    private fun editRgbCurve(priority: Int, first: ModuleLayouts.Field?, change: (RgbCurveParams) -> Unit): EditOutcome {
        val before = RgbCurveParams.read { f -> session.value(f, priority) ?: f.neutral }
        val after = before.copy().also(change)
        val fields = listOfNotNull(first) + ModuleLayouts.RGB_CURVE.filter { it != first && after[it] != before[it] }
        if (fields.isEmpty()) return session.set(ModuleLayouts.RC_AUTOSCALE, before[ModuleLayouts.RC_AUTOSCALE], priority)
        for (f in fields) {
            val outcome = session.set(f, after[f], priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /**
     * rgbcurve.c's control changes: the mode and "compensate middle gray" run gui_changed's cascades (only when the
     * value really changes, like a bauhaus callback), an "interpolation method" sets all three curves' type.
     */
    private fun rgbCurveChanged(p: RgbCurveParams, field: ModuleLayouts.Field, target: Float) {
        when (field) {
            ModuleLayouts.RC_AUTOSCALE -> {
                val mode = Math.round(target)
                if (mode == p.autoscale) return
                p.autoscale = mode
                RgbCurveMath.autoscaleChanged(p)
            }
            ModuleLayouts.RC_COMPENSATE -> {
                val on = target >= 0.5f
                if (on == p.compensate) return
                p.compensate = on
                RgbCurveMath.compensateChanged(p)
            }
            ModuleLayouts.RC_PRESERVE -> p.preserve = Math.round(target)
            in ModuleLayouts.RC_TYPE -> RgbCurveMath.setType(p, Math.round(target))
            in ModuleLayouts.RC_NUM_NODES -> p.numNodes[ModuleLayouts.RC_NUM_NODES.indexOf(field)] = Math.round(target)
            else -> {
                val i = field.offset / 8
                if (field.offset % 8 == 0) p.x[i / RgbCurveParams.MAX_NODES][i % RgbCurveParams.MAX_NODES] = target
                else p.y[i / RgbCurveParams.MAX_NODES][i % RgbCurveParams.MAX_NODES] = target
            }
        }
    }

    /**
     * One finished gesture of the rgb curve graph (a drag, a double-tap reset, a long-press add/delete): the fields
     * that differ from the instance are set together, so the preview renders once. Unchanged params add no edit.
     */
    fun setRgbCurve(panelId: String, after: RgbCurveParams): EditOutcome {
        val priority = instanceOf(panelId)
        for ((f, v) in after.changes(rgbCurveParams(panelId))) {
            val outcome = session.set(f, v, priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /** The "create curve" picker's measurement (dd_host_pick_stats) applied to tab [channel] like color_picker_apply. */
    fun rgbCurveCreateCurve(panelId: String, channel: Int, stats: FloatArray, kind: RgbCurveMath.CreateCurve): EditOutcome =
        editRgbCurve(instanceOf(panelId), null) { RgbCurveMath.createCurve(it, channel, stats, kind) }

    /** The rgb levels params of [panelId] (the module defaults while the instance does not exist). */
    fun rgbLevelsParams(panelId: String): RgbLevelsParams {
        val priority = instanceOf(panelId)
        return RgbLevelsParams.read { f -> session.value(f, priority) ?: f.neutral }
    }

    /** One finished gesture of the rgb levels graph or picker result: the changed fields together (one render). */
    fun setRgbLevels(panelId: String, after: RgbLevelsParams): EditOutcome {
        val priority = instanceOf(panelId)
        for ((f, v) in after.changes(rgbLevelsParams(panelId))) {
            val outcome = session.set(f, v, priority)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    /** A black/gray/white picker's measurement (the box mean of R, dd_host_pick_stats value 0) on tab [channel]. */
    fun rgbLevelsPick(panelId: String, channel: Int, which: Int, stats: FloatArray): EditOutcome {
        val p = rgbLevelsParams(panelId)
        if (!RgbLevelsEditor.applyPick(p, channel, which, stats[0])) return EditOutcome.APPLIED
        return setRgbLevels(panelId, p)
    }

    /**
     * "auto" / "auto region": _auto_levels from dd_host_pick_stats' per-pixel extremes; desktop switches the module on
     * first (_auto_levels_callback), so does this.
     */
    fun rgbLevelsAuto(panelId: String, channel: Int, stats: FloatArray): EditOutcome {
        val p = rgbLevelsParams(panelId)
        RgbLevelsEditor.autoLevels(p, channel, stats)
        val outcome = setRgbLevels(panelId, p)
        if (outcome != EditOutcome.APPLIED || session.enabled(RGB_LEVELS, instanceOf(panelId)) == true) return outcome
        return setModuleOn(panelId, true)
    }

    // ---- retouch (its own full-screen editor: draw the target, place the source) -------------

    /**
     * Opens the full-screen retouch editor on the card's instance; `null` while the module cannot be edited
     * or the engine lacks the mask capability. Unlike the generic mask editor this one also carries the
     * instance's params blob (the `rt_forms` array, synced with the group children on accept).
     */
    fun openRetouchEditor(panelId: String): RetouchEditor? {
        val operation = operationOf(panelId)
        if (operation != RETOUCH) return null
        if (!EngineProtocol.MASKS_SUPPORTED) return null
        val priority = instanceOf(panelId)
        val state = maskStateOf(operation, priority) ?: return null
        val pending = session.pendingEdit(operation, priority)
        val blendBytes = pending?.blend ?: state.blend?.toByteArray() ?: return null
        // the complete form list also for a retouch instance not yet in the history (like openMaskEditorForOperation):
        // the accept replaces the whole set, so starting empty would drop other modules' forms and reuse their ids
        val forms = pending?.masks ?: session.effectiveForms()
        val params = pending?.params ?: session.paramsOf(operation, priority) ?: return null
        return RetouchEditor(operation, priority, blendBytes, forms, params)
    }

    /**
     * The editor's check button: one retouch edit — params (with `rt_forms` synced to the drawn forms),
     * blend and the complete form list coalesce into one history item — and the module switched on.
     */
    fun acceptRetouchEditor(editor: RetouchEditor): EditOutcome {
        val params = editor.params()
        val outcome = session.setParams(editor.operation, editor.priority, params)
        if (outcome != EditOutcome.APPLIED) return outcome
        val mask = session.setMask(editor.operation, editor.priority, editor.blendBytes(), editor.forms())
        if (mask != EditOutcome.APPLIED) return mask
        return session.setEnabled(editor.operation, true, editor.priority)
    }

    /**
     * The edits the retouch editor's preview button renders: the pending edits with the instance's current
     * params (`rt_forms` synced), blend and forms in place of its pending edit — nothing is applied to the
     * session, the check button still applies them.
     */
    fun retouchPreviewEdits(editor: RetouchEditor): List<SidecarEdit> {
        val preview = session.retouchPreviewEdit(editor.operation, editor.priority, editor.params(), editor.blendBytes(), editor.forms())
        return session.edits.filter { it.operation != editor.operation || it.priority != editor.priority } + listOfNotNull(preview)
    }

    // ---- denoise (profiled) (its own full-screen wavelet curve editor) -------------

    /**
     * Opens the full-screen "Edit denoise" wavelet curve editor on the card's instance; `null` while the module
     * cannot be edited or the mode is not a wavelet mode (desktop hides box_wavelets, graph included, otherwise).
     * The editor works on the instance's whole params blob (the x/y curve arrays are not single fields).
     */
    fun openDenoiseEditor(panelId: String): DenoiseEditor? {
        val module = moduleOf(panelId) ?: return null
        if (module.id != DENOISEPROFILE) return null
        val instance = instanceOf(panelId)
        if (!session.canEdit(ModuleLayouts.DN_STRENGTH, instance)) return null
        val mode = Math.round(session.value(ModuleLayouts.DN_MODE, instance) ?: ModuleLayouts.DN_MODE.neutral)
        if (mode != 1 && mode != 4) return null // wavelets, wavelets auto
        val params = session.paramsOf(module.operation, instance)
            ?: ModuleLayouts.defaultParams(module.operation, raw = session.raw) ?: return null
        return DenoiseEditor(module.operation, instance, params)
    }

    /** The editor's check button: the edited curve arrays land as one whole-params edit (like retouch's). */
    fun acceptDenoiseEditor(editor: DenoiseEditor): EditOutcome =
        session.setParams(editor.operation, editor.priority, editor.params())

    /**
     * The edits the denoise editor's photo renders while the curve is being edited: the pending edits with the
     * instance's params as drawn now ([editor]) in place of its pending edit — nothing is applied to the session.
     */
    fun denoisePreviewEdits(editor: DenoiseEditor): List<SidecarEdit> {
        val preview = session.paramsPreviewEdit(editor.operation, editor.priority, editor.params())
        return session.edits.filter { it.operation != editor.operation || it.priority != editor.priority } + listOfNotNull(preview)
    }

    /**
     * "Pick raster file" on the external raster masks card: stores the picked file's directory and name in the
     * instance's params (rasterfile v1 `path[2048]`/`file[2048]`, which the engine joins at process time) as one
     * whole-params edit, like the retouch and denoise editors. The caller has already copied the file into the
     * app's private storage, where the in-process engine can read it from disk.
     */
    fun setRasterFile(panelId: String, path: String, file: String): EditOutcome {
        val module = moduleOf(panelId) ?: return EditOutcome.NO_SUCH_INSTANCE
        if (module.id != RASTERFILE) return EditOutcome.NO_SUCH_INSTANCE
        val instance = instanceOf(panelId)
        if (!session.canEdit(ModuleLayouts.RF_MODE, instance)) return EditOutcome.NO_SUCH_INSTANCE
        var params = session.paramsOf(module.operation, instance)
            ?: ModuleLayouts.defaultParams(module.operation, raw = session.raw)
            ?: return EditOutcome.NO_SUCH_INSTANCE
        // dt_strlcpy_to_fixed semantics: zero-terminated within the 2048-byte fields
        params = ModuleLayouts.writeString(ModuleLayouts.RF_PATH, params, path.take(2047))
        params = ModuleLayouts.writeString(ModuleLayouts.RF_FILE, params, file.take(2047))
        return session.setParams(module.operation, instance, params)
    }

    // ---- raster masks (the blend params' raster fields; no drawn forms involved) -------------

    /**
     * The raster-mask sources a module can use, like blend_gui.c's raster combo: instances of modules earlier
     * in the pixelpipe (iop order) that advertise a raster mask — the IOP_FLAGS_WRITE_RASTER modules always,
     * any other module while its mask mode has ENABLED without RASTER (dt_iop_advertise_rastermask,
     * imageop.c:1891). The label is the history item's name (dt_history_item_get_name).
     */
    fun rasterSources(forOperation: String, displayReferred: Boolean): List<RasterSource> {
        val order = pipelineOrder(displayReferred)
        val target = order[forOperation] ?: return emptyList()
        val out = mutableListOf<RasterSource>()
        for (op in (session.historyOperations() + EngineProtocol.EDITABLE_OPERATIONS).distinct()) {
            val pos = order[op] ?: continue
            if (pos >= target) continue // desktop lists only modules earlier in the pipe
            for (pr in session.instancePriorities(op)) {
                val advertises = op in WRITE_RASTER_OPERATIONS || run {
                    val mm = maskStateOf(op, pr)?.blend?.maskMode ?: 0
                    mm and MaskMode.ENABLED != 0 && mm and MaskMode.RASTER == 0
                }
                if (!advertises) continue
                val title = MODULES.firstOrNull { it.operation == op }?.title ?: op
                val label = session.labelOf(op, pr).takeUnless { it.isEmpty() || it.startsWith("_builtin") }
                out += RasterSource(op, pr, if (label != null) "$title ($label)" else if (pr == 0) title else "$title ${pr + 1}")
            }
        }
        return out
    }

    /**
     * The wand button of a toneequal compensation slider: computes the auto-adjust value from the preview's
     * raw log-luminance histogram [baseHist] (ToneEqualGeometry.autoExposureBoost/autoContrastBoost, ported
     * from desktop's auto_adjust_*_boost) and applies it through the normal edit path.
     */
    fun toneEqualAutoAdjust(fieldId: String, baseHist: IntArray, priority: Int = 0): EditOutcome {
        if (fieldId !in ModuleLayouts.TONE_EQUAL_AUTO_FIELDS) return EditOutcome.NO_SUCH_INSTANCE
        if (!session.canEdit(ModuleLayouts.TE_EXPOSURE_BOOST, priority)) return EditOutcome.NO_SUCH_INSTANCE
        fun rd(f: ModuleLayouts.Field) = session.value(f, priority) ?: f.neutral
        val exposure = rd(ModuleLayouts.TE_EXPOSURE_BOOST)
        val contrast = rd(ModuleLayouts.TE_CONTRAST_BOOST)
        val newValue = if (fieldId == ModuleLayouts.TE_EXPOSURE_BOOST.id) {
            ToneEqualGeometry.autoExposureBoost(baseHist, exposure, contrast)
        } else {
            ToneEqualGeometry.autoContrastBoost(
                baseHist, exposure, contrast, Math.round(rd(ModuleLayouts.TE_DETAILS)), rd(ModuleLayouts.TE_FEATHERING),
            )
        }
        return set(fieldId, newValue, priority)
    }

    /** The vignette overlay editor's params; `null` while the module cannot be edited. */
    fun vignetteParams(): VignetteGeometry.Params? {
        if (!session.canEdit(ModuleLayouts.VIGNETTE_SCALE)) return null
        return VignetteGeometry.Params(
            read(ModuleLayouts.VIGNETTE_SCALE), read(ModuleLayouts.VIGNETTE_FALLOFF),
            read(ModuleLayouts.VIGNETTE_CENTER_X), read(ModuleLayouts.VIGNETTE_CENTER_Y),
            read(ModuleLayouts.VIGNETTE_AUTORATIO) >= 0.5f, read(ModuleLayouts.VIGNETTE_WHRATIO),
        )
    }

    /** The overlay editor's check button: the dragged values (incl. the width/height ratio) as one vignette edit. */
    fun acceptVignetteEditor(p: VignetteGeometry.Params): EditOutcome {
        for ((f, v) in listOf(
            ModuleLayouts.VIGNETTE_SCALE to p.scale, ModuleLayouts.VIGNETTE_FALLOFF to p.falloff,
            ModuleLayouts.VIGNETTE_CENTER_X to p.centerX, ModuleLayouts.VIGNETTE_CENTER_Y to p.centerY,
            ModuleLayouts.VIGNETTE_WHRATIO to p.whratio,
        )) {
            val outcome = set(f.id, v)
            if (outcome != EditOutcome.APPLIED) return outcome
        }
        return EditOutcome.APPLIED
    }

    private fun legacyClippingActive(): Boolean = try {
        SidecarModules.instanceState(session.parsedOf(session.baseline.bytes), "clipping", 0) is InstanceState.Active
    } catch (e: XmpFormatException) {
        false
    }

    fun resetModule(panelId: String) {
        moduleOf(panelId)?.let { session.discard(it.operation, instanceOf(panelId)) }
        if (panelId.substringBefore('#') == COLOR_CALIBRATION) ccState = null
        // like desktop's gui_reset, a reset drops the perspective structure
        if (panelId == ASHIFT) perspectiveStructure = null
        refreshFrameAspect()
    }

    fun resetAll() {
        session.reset()
        ccState = null
        refreshFrameAspect()
    }

    val hasPendingEdits: Boolean get() = session.edits.isNotEmpty()

    /**
     * Moves to history panel row [row] (0-based, see [historySteps]): a saved sidecar step rewinds the opened
     * history to it (dropping the pending edits), a pending step moves the edit cursor (later steps undone, earlier
     * undone ones restored). Returns `false` for an out-of-range row, changing nothing.
     */
    fun selectHistoryStep(row: Int): Boolean {
        val savedCount = savedHistoryEnd()
        val baseCount = if (savedCount == 0) 1 else 0
        // while a compression is pending the saved rows show the compressed stack; they become selectable
        // again once the compression is saved or cleared
        if (session.isCompressed && row in 0 until baseCount + savedCount) return false
        val ok = when {
            row < 0 -> false
            row < baseCount + savedCount -> session.selectSavedStep(row + 1 - baseCount)
            else -> session.selectPendingStep(row - baseCount - savedCount + 1)
        }
        if (!ok) return false
        ccState = null
        refreshFrameAspect()
        if (session.rewound) notice = "Rewound to an older history step; Save XMP keeps it."
        return true
    }

    /**
     * The deprecated modules (darktable's IOP_FLAGS_DEPRECATED) present in the opened history, as name-only
     * headers with a stop sign: rendered and exported like desktop, but never editable or interactive.
     */
    fun deprecatedModules(): List<ModuleGroups.Missing> =
        session.historyOperations().filter { it in ModuleLayouts.DEPRECATED_OPERATIONS }
            .map { ModuleGroups.Missing(it, ModuleGroups.nameOf(it), deprecated = true) }

    /**
     * The history panel's rows, read from the opened sidecar plus the session's pending edits: one row per active
     * sidecar history item (the saved steps), then one row per pending or undone edit in the order the modules were
     * first changed. [HistoryStep.current] marks the state the preview shows.
     */
    fun historySteps(): List<HistoryStep> {
        val saved = savedHistoryItems()
        val base = if (saved.isEmpty()) listOf(HistoryStep(baseLabel(), null, true, false)) else emptyList()
        val savedRows = saved.map { HistoryStep(savedLabel(it), it.operation, true, false) }
        val savedCount = savedRows.size
        val pendingRows = session.history.map { HistoryStep(stepLabel(it), it.operation, false, false) }
        val rows = base + savedRows + pendingRows
        // a pending step is current when one is applied; otherwise the active saved step (the cursor);
        // with a pending compression the compressed stack's top is the active saved step
        val current = if (session.historyIndex > 0) savedCount + session.historyIndex
        else ((if (session.isCompressed) savedCount else session.activeSavedEnd) + base.size).coerceAtLeast(1)
        return rows.mapIndexed { i, r -> r.copy(current = i == current - 1) }
    }

    /** Whether a save would write something: pending edits, a rewound (truncated) or a compressed history. */
    val hasChanges: Boolean get() = session.edits.isNotEmpty() || session.baselineChanged

    /**
     * Whether the history panel's compress button has something to do: no compression pending, no rewind
     * pending (desktop compresses only with `history_end` at the top of the stack) and duplicates in the stack.
     */
    val canCompress: Boolean
        get() = !session.isCompressed && !session.rewound && SidecarModules.compressHistory(session.opened.bytes) != null

    /**
     * The history panel's "compress history stack" button (darktable desktop): collapses the saved stack to
     * one item per module instance, pending until Save XMP publishes it; tapping again cancels a pending
     * compression. The rendered image does not change. Returns `false` when nothing can change.
     */
    fun compressHistory(): Boolean {
        if (session.isCompressed) {
            session.clearCompress()
            return true
        }
        if (!session.compress()) return false
        notice = "History compressed; Save XMP keeps it."
        return true
    }

    private fun savedHistoryEnd(): Int = session.panelHistory().end

    private fun savedHistoryItems(): List<SidecarHistoryItem> = session.panelHistory().let { it.items.take(it.end) }

    private fun baseLabel() = if (session.opened.existsOnDisk) "As opened" else "Default (no XMP yet)"

    private fun savedLabel(item: SidecarHistoryItem): String {
        val title = MODULES.firstOrNull { it.operation == item.operation }?.title ?: item.operation
        val named = if (item.name.isNotEmpty()) "$title ${item.name}" else title
        return if (item.enabled) named else "$named (off)"
    }

    private fun stepLabel(e: SidecarEdit): String {
        val title = MODULES.firstOrNull { it.operation == e.operation }?.title ?: e.operation
        return if (e.enabled) title else "$title (off)"
    }

    companion object {
        const val ORIENTATION = "orientation"
        const val WHITE_BALANCE = "whiteBalance"
        const val COLOR_CALIBRATION = "colorCalibration"
        const val COLOR_BALANCE_RGB = "colorBalanceRgb"
        const val CROP = "crop"
        const val HIGHLIGHTS = "highlights"
        const val ASHIFT = "ashift"
        private const val ASHIFT_OPERATION = "ashift"
        const val LENS = "lens"
        private const val LENS_OPERATION = "lens"
        const val VIGNETTE = "vignette"
        const val TONE_EQUAL = "toneEqual"
        const val SIGMOID = "sigmoid"
        const val PRIMARIES = "primaries"
        const val NLMEANS = "nlmeans"
        const val HAZEREMOVAL = "hazeremoval"
        const val HOTPIXELS = "hotpixels"
        const val CACORRECT = "cacorrect"
        const val CACORRECT_RGB = "cacorrectrgb"
        const val GRAIN = "grain"
        const val CENSORIZE = "censorize"
        const val BLURS = "blurs"
        const val ENLARGE_CANVAS = "enlargeCanvas"
        const val FRAMING = "framing"
        const val RETOUCH = "retouch"
        const val COLOR_HARMONIZER = "colorharmonizer"
        const val DENOISEPROFILE = "denoiseprofile"
        const val RASTERFILE = "rasterfile"
        const val GRADUATEDND = "graduatednd"
        const val AGX = "agx"
        const val FILMIC = "filmicrgb"
        const val ATROUS = "atrous"
        const val DIFFUSE = "diffuse"
        const val RAWPREPARE = "rawprepare"
        const val DEMOSAIC = "demosaic"
        const val COLORIN = "colorin"
        const val COLOROUT = "colorout"
        const val RGB_CURVE = "rgbcurve"
        const val RGB_LEVELS = "rgblevels"
        const val BLOOM = "bloom"
        /** rawprepare.c's and demosaic.c's "non_raw" pages. */
        const val NOTE_RAWPREPARE_NOT_RAW = "Raw black/white point correction only works for the sensors that need it."
        const val NOTE_DEMOSAIC_NOT_RAW = "Not applicable: demosaicing is only used for color raw images."
        const val NOTE_CAPTURE_RADIUS_AUTO = "Radius 0 is calculated from the raw data on every run."
        const val NOTE_COLOROUT = "The darkroom shows the display profile; the export profile applies to exports."
        const val COLOR_EQUALIZER = "colorEqualizer"
        const val CE_OPTIONS_SECTION = "options"
        const val NOTE_AUTOCROP_FAILED = "Automatic cropping failed."
        const val NOTE_ASHIFT_WAITING = "Rotate and perspective can be changed once the preview is shown."
        const val NOTE_ASHIFT_NO_ORIENTATION =
            "This photo's own orientation could not be read, so the rotation and perspective editors cannot be used."
        /** ashift.c `do_fit`'s messages. */
        val NOTE_FIT_NOT_ENOUGH_LINES =
            "Not enough structure for automatic correction: minimum ${AshiftFit.MINIMUM_FITLINES} lines in each relevant direction."
        const val NOTE_FIT_FAILED = "Automatic correction failed, please correct manually."
        const val NOTE_NO_STRUCTURE = "Could not detect structural data in image."
        const val NOTE_HIGHLIGHTS_NON_RAW =
            "Only \"clip highlights\" is available for non-raw images; darktable always clips them."

        /** Fujifilm RAFs are taken as X-Trans (most are; the few Bayer RAFs then just lack guided laplacians). */
        fun isXTrans(fileName: String): Boolean = fileName.endsWith(".raf", ignoreCase = true)
        /** darktable 5.6.2 modules with IOP_FLAGS_WRITE_RASTER (their iop flags()): they always advertise a raster mask. */
        private val WRITE_RASTER_OPERATIONS = setOf("rasterfile", "highlights")
        private const val CROP_OPERATION = "crop"
        private val CROP_EDGES = listOf(
            ModuleLayouts.CROP_LEFT, ModuleLayouts.CROP_TOP, ModuleLayouts.CROP_RIGHT, ModuleLayouts.CROP_BOTTOM,
        )
        const val NOTE_LEGACY_CLIPPING =
            "This photo also uses the deprecated \"crop and rotate\" (clipping) module. It is left unchanged and crops too."

        private val MODULES = listOf(
            Module(WHITE_BALANCE, "White balance", "temperature", ModuleLayouts.WHITE_BALANCE),
            Module(HIGHLIGHTS, "Highlight reconstruction", "highlights", ModuleLayouts.HIGHLIGHTS),
            Module("exposure", "Exposure", "exposure", listOf(
                    ModuleLayouts.EXPOSURE, ModuleLayouts.EXPOSURE_BLACK,
                    ModuleLayouts.EXPOSURE_COMPENSATE_BIAS, ModuleLayouts.EXPOSURE_COMPENSATE_HILITE,
                ),
            ),
            Module(
                COLOR_CALIBRATION, "Color calibration", "channelmixerrgb", ModuleLayouts.COLOR_CALIBRATION,
                ModuleLayouts.CC_PAGES,
            ),
            Module(
                COLOR_BALANCE_RGB, "Color balance rgb", "colorbalancergb", ModuleLayouts.COLOR_BALANCE_RGB,
                ModuleLayouts.CB_PAGES,
            ),
            Module(PRIMARIES, "RGB primaries", "primaries", ModuleLayouts.PRIMARIES),
            Module(NLMEANS, "Astrophoto denoise", "nlmeans", ModuleLayouts.NLMEANS),
            Module(COLOR_EQUALIZER, "Color equalizer", "colorequal", ModuleLayouts.COLOR_EQUALIZER, ModuleLayouts.CE_PAGES),
            Module("localContrast", "Local contrast", "bilat", ModuleLayouts.LOCAL_CONTRAST),
            Module(
                "sharpen", "Sharpen", "sharpen",
                listOf(ModuleLayouts.SHARPEN_RADIUS, ModuleLayouts.SHARPEN_AMOUNT, ModuleLayouts.SHARPEN_THRESHOLD),
            ),
            Module(ORIENTATION, "Orientation", "flip", listOf(ModuleLayouts.ORIENTATION)),
            Module(ASHIFT, "Rotate and perspective", ASHIFT_OPERATION, ModuleLayouts.ASHIFT_CONTROLS),
            Module(CROP, "Crop", CROP_OPERATION, ModuleLayouts.CROP),
            Module(LENS, "Lens correction", LENS_OPERATION, ModuleLayouts.LENS),
            Module(VIGNETTE, "Vignette", "vignette", ModuleLayouts.VIGNETTE),
            Module(TONE_EQUAL, "Tone equalizer", "toneequal", ModuleLayouts.TONE_EQUAL, ModuleLayouts.TE_PAGES),
            Module(SIGMOID, "Sigmoid", "sigmoid", ModuleLayouts.SIGMOID),
            // appended last: the group view sorts the cards by pipeline position anyway (ModuleGroups.visible)
            Module(HAZEREMOVAL, "Haze removal", "hazeremoval", ModuleLayouts.HAZEREMOVAL),
            Module(HOTPIXELS, "Hot pixels", "hotpixels", ModuleLayouts.HOTPIXELS),
            // cacorrect is "raw chromatic aberrations" (cacorrectrgb, "chromatic aberrations", is a different module)
            Module(CACORRECT, "Raw chromatic aberrations", "cacorrect", ModuleLayouts.CACORRECT),
            Module(CACORRECT_RGB, "Chromatic aberrations", "cacorrectrgb", ModuleLayouts.CACORRECT_RGB),
            Module(GRAIN, "Grain", "grain", ModuleLayouts.GRAIN),
            Module(CENSORIZE, "Censorize", "censorize", ModuleLayouts.CENSORIZE),
            Module(BLURS, "Blurs", "blurs", ModuleLayouts.BLURS),
            Module(ENLARGE_CANVAS, "Enlarge canvas", "enlargecanvas", ModuleLayouts.ENLARGE_CANVAS),
            Module(FRAMING, "Framing", "borders", ModuleLayouts.FRAMING),
            Module(RETOUCH, "Retouch", "retouch", ModuleLayouts.RETOUCH),
            Module(COLOR_HARMONIZER, "Color harmonizer", "colorharmonizer", ModuleLayouts.COLOR_HARMONIZER),
            Module(DENOISEPROFILE, "Denoise (profiled)", "denoiseprofile", ModuleLayouts.DENOISEPROFILE),
            Module(RASTERFILE, "External raster masks", "rasterfile", ModuleLayouts.RASTERFILE),
            Module(GRADUATEDND, "Graduated density", "graduatednd", ModuleLayouts.GRADUATEDND),
            Module(AGX, "AgX", "agx", ModuleLayouts.AGX, listOf(ModuleLayouts.AGX_PAGE_SETTINGS, ModuleLayouts.AGX_PAGE_PRIMARIES)),
            Module(FILMIC, "Filmic rgb", "filmicrgb", ModuleLayouts.FILMIC, ModuleLayouts.FILMIC_PAGES),
            Module(ATROUS, "Contrast equalizer", "atrous", ModuleLayouts.ATROUS),
            Module(DIFFUSE, "Diffuse or sharpen", "diffuse", ModuleLayouts.DIFFUSE),
            // the always-on modules of every RAW import: one instance, no on/off button (hide_enable_button)
            Module(RAWPREPARE, "Raw black/white point", "rawprepare", ModuleLayouts.RAWPREPARE, alwaysOn = true),
            Module(DEMOSAIC, "Demosaic", "demosaic", ModuleLayouts.DEMOSAIC, alwaysOn = true),
            Module(COLORIN, "Input color profile", "colorin", ModuleLayouts.COLORIN, alwaysOn = true),
            Module(COLOROUT, "Output color profile", "colorout", ModuleLayouts.COLOROUT, alwaysOn = true),
            Module(RGB_CURVE, "RGB curve", "rgbcurve", ModuleLayouts.RGB_CURVE),
            Module(RGB_LEVELS, "RGB levels", "rgblevels", ModuleLayouts.RGB_LEVELS),
            Module(BLOOM, "Bloom", "bloom", ModuleLayouts.BLOOM),
        )
    }
}