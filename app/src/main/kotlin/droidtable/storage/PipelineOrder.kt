// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * Where the app's modules sit in a photo's pixelpipe, from the sidecar's `iop_order_version` and `iop_order_list`
 * (darktable 5.6.2 iop_order.c). Only the relative order of the operations the app edits is kept: the built-in
 * tables are reduced to them, in the order of darktable's `legacy_order`, `v30_order`, `v30_jpg_order`, `v50_order`
 * and `v50_jpg_order` arrays (the array position decides, the JPG tables repeat some float values).
 * Positions grow along the pipe; a bigger one is processed later.
 */
object PipelineOrder {
    const val CUSTOM = 0
    const val LEGACY = 1
    const val V30 = 2
    const val V30_JPG = 3
    const val V50 = 4
    const val V50_JPG = 5

    private fun ops(list: String) = list.split(',')

    private val LEGACY_OPS = ops(
        "rawprepare,temperature,rasterfile,highlights,cacorrect,hotpixels,demosaic,denoiseprofile,exposure,retouch,lens," +
            "cacorrectrgb,ashift,flip,enlargecanvas,toneequal,crop,graduatednd,hazeremoval,colorin,channelmixerrgb,diffuse," +
            "censorize,blurs,primaries,colorharmonizer,colorequal,colorbalancergb,bloom,nlmeans,atrous,bilat,sigmoid,agx," +
            "filmicrgb,rgblevels,rgbcurve,sharpen,grain,colorout,vignette,borders",
    )
    /** v30_order and v50_order (the same for the app's modules). */
    private val V30_OPS = ops(
        "rawprepare,temperature,rasterfile,highlights,cacorrect,hotpixels,demosaic,denoiseprofile,lens,cacorrectrgb," +
            "hazeremoval,ashift,flip,enlargecanvas,retouch,exposure,toneequal,crop,graduatednd,colorin,channelmixerrgb," +
            "diffuse,censorize,blurs,primaries,nlmeans,atrous,sharpen,colorharmonizer,colorequal,colorbalancergb,rgbcurve," +
            "rgblevels,sigmoid,agx,filmicrgb,bilat,bloom,grain,vignette,colorout,borders",
    )
    /** v50_jpg_order: like v5.0 except that colorin runs right after demosaic. */
    private val V50_JPG_OPS = V30_OPS.toMutableList().apply {
        remove("colorin")
        add(indexOf("demosaic") + 1, "colorin")
    }.toList()
    /** v30_jpg_order: like v5.0 JPG except that agx runs before sigmoid. */
    private val V30_JPG_OPS = V50_JPG_OPS.toMutableList().apply {
        val sigmoid = indexOf("sigmoid")
        set(sigmoid, "agx")
        set(sigmoid + 1, "sigmoid")
    }.toList()

    /** The operations of the built-in order [version] (1..5), first processed first; `null` for any other value. */
    fun builtIn(version: Int): List<String>? = when (version) {
        LEGACY -> LEGACY_OPS
        V30, V50 -> V30_OPS
        V30_JPG -> V30_JPG_OPS
        V50_JPG -> V50_JPG_OPS
        else -> null
    }

    /**
     * darktable's `_ioppr_get_default_iop_order_version`: legacy for the display-referred workflow, v5.0 otherwise
     * (its JPG check tests `DT_IMAGE_HDR`, so a JPEG also gets v5.0).
     */
    fun defaultVersion(displayReferred: Boolean): Int = if (displayReferred) LEGACY else V50

    /**
     * Positions of the app's operations. A custom order (0) uses its list: the first instance of an operation decides,
     * and an operation the list lacks goes before the pipe start, in v5.0 order. A missing, unknown or unreadable
     * version uses [defaultVersion].
     */
    fun positions(version: Int?, list: String?, displayReferred: Boolean): Map<String, Int> {
        if (version == CUSTOM && list != null) {
            val listed = list.split(',').chunked(2).filter { it.size == 2 }.map { it[0].trim() }
            val result = HashMap<String, Int>()
            listed.forEachIndexed { i, op -> result.putIfAbsent(op, i) }
            V30_OPS.forEachIndexed { i, op -> result.putIfAbsent(op, i - V30_OPS.size) }
            return result
        }
        val ops = version?.let(::builtIn) ?: builtIn(defaultVersion(displayReferred))!!
        return ops.withIndex().associate { it.value to it.index }
    }

    /** [positions] of a sidecar; an unreadable one uses the default order. */
    fun of(sidecar: ByteArray, displayReferred: Boolean): Map<String, Int> {
        val description = runCatching { XmpCanonical.versionedDescription(XmpCanonical.parse(sidecar)) }.getOrNull()
            ?: return positions(null, null, displayReferred)
        val version = description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_version").trim().toIntOrNull()
        val list = description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_list").takeIf { it.isNotEmpty() }
        return positions(version, list, displayReferred)
    }
}
