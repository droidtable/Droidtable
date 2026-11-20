// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendParams
import droidtable.storage.MaskType
import kotlin.math.abs

/**
 * The "Edit graduated density" view's state: the module's line as one straight gradient form in the module's own
 * frame (a [MaskEditor] in single-line mode, so the mask canvas draws and drags it: the anchor or the line moves it,
 * the arrow handle rotates it, the dashed ramp edges set the hardness, a drag with the gradient tool draws a new line).
 * [space] is the graduatednd instance's buffer (dd_host_module_geometry); the form converts to rotation, offset and
 * hardness through [GraduatedndGeometry]. Nothing reaches the edit session until the view is accepted
 * ([DarkroomModel.acceptGraduatedndEditor]); cancelling drops this object.
 *
 * Pure JVM logic; JVM-tested in GraduatedndTest. The drawing and wiring live in GraduatedndScreens.kt.
 */
class GraduatedndEditor(
    val operation: String,
    val priority: Int,
    /** The params the view opened with (pending edit first). */
    val initial: GraduatedndGeometry.Params,
    private val offsetMin: Float = -100f,
    private val offsetMax: Float = 200f,
) {
    /** The single line; its blend is a placeholder and never saved. */
    val mask = MaskEditor(operation, priority, ByteArray(BlendParams.SIZE), emptyList(), singleLine = true)

    /** The module's frame; set from the engine's module geometry, then [seed]. */
    var space: MaskSpace
        get() = mask.space
        set(value) { mask.space = value }

    /** The hardness (percent) the line carries; only a dragged ramp edge changes it. */
    var hardness: Float = initial.hardness
        private set
    private var lastId: Int? = null
    private var lastCompression = Float.NaN

    /** Places the line of [initial] (call once [space] is known) and selects it. */
    fun seed() {
        val line = GraduatedndGeometry.paramsToLine(initial.rotation, initial.offset, initial.hardness, space)
        lastId = mask.addShape(MaskType.GRADIENT, listOf(line), name = "graduated line")
        lastCompression = line.compression
    }

    /**
     * Keeps the form within what the module can express after a change: a straight line whose ramp half-width is the
     * one of a module hardness. A dragged ramp edge (same line, new compression) sets [hardness] (clamped to the
     * module's 0..100 %); any other change — a move, a rotation (the width of one hardness depends on the rotation
     * on a non-square image), a newly drawn line — keeps [hardness] and re-derives the width.
     */
    fun normalize() {
        val p = mask.linePoint() ?: return
        val id = mask.children.firstOrNull()?.first?.formId
        val rotation = GraduatedndGeometry.lineToParams(p, space, offsetMin, offsetMax).rotation
        if (id == lastId && abs(p.compression - lastCompression) > 1e-6f) {
            hardness = GraduatedndGeometry.compressionToHardness(p.compression, rotation, space)
        }
        val compression = GraduatedndGeometry.hardnessToCompression(hardness, rotation, space)
        if (abs(compression - p.compression) > 1e-6f || p.curvature != 0f) mask.setLine(p.copy(compression = compression, curvature = 0f))
        if (mask.selectedId == null && id != null) mask.select(id)
        lastId = id
        lastCompression = compression
    }

    /** The current params, or [initial] while there is no line. */
    fun params(): GraduatedndGeometry.Params =
        mask.linePoint()?.let { GraduatedndGeometry.lineToParams(it, space, offsetMin, offsetMax).copy(hardness = hardness) }
            ?: initial

    /** Whether the line differs from the opened params (beyond float noise of the round trip). */
    fun changed(): Boolean {
        val p = params()
        return abs(GraduatedndGeometry.wrapDegrees(p.rotation - initial.rotation)) > 1e-3f ||
            abs(p.offset - initial.offset) > 1e-3f || abs(p.hardness - initial.hardness) > 1e-3f
    }
}
