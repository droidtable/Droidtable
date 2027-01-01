// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import droidtable.storage.Masks
import droidtable.storage.SidecarEdit
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Builds a [RenderRequest] from user-selected content (Storage Access Framework) URIs in the UI process.
 *
 * The URI grants stay with the UI process: it opens the descriptors and the engine process only ever
 * sees file descriptors (read-only for RAW and XMP), so it cannot reach anything else the user owns.
 * To keep access across app restarts the UI must call `takePersistableUriPermission` when the user
 * picks a file; that is not the engine's business.
 */
object SafRequests {
    /** Opens the three descriptors. The caller closes them with [close] when the request is finished. */
    fun create(
        resolver: ContentResolver,
        raw: Uri,
        sidecar: Uri?,
        output: Uri,
        maxDimension: Int,
        edits: List<SidecarEdit> = emptyList(),
        sessionKey: String = "",
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
        maskOperation: String? = null,
        maskPriority: Int = 0,
        highlightMask: Boolean = false,
        maskDisplay: Int = 0,
        focusOperation: String? = null,
        focusPriority: Int = 0,
        regionRect: FloatArray? = null,
        regionWidth: Int = 0,
        retouchScale: Int = 0,
        embeddedPreview: Boolean = false,
        ashiftInput: Boolean = false,
        ashiftPriority: Int = 0,
    ): RenderRequest {
        val opened = mutableListOf<ParcelFileDescriptor>()
        try {
            fun open(uri: Uri, mode: String) =
                (resolver.openFileDescriptor(uri, mode) ?: throw FileNotFoundException("Cannot open $uri"))
                    .also { opened += it }
            return RenderRequest().apply {
                protocolVersion = EngineProtocol.VERSION
                requestId = UUID.randomUUID().toString().replace("-", "").take(32)
                val rawDisplayName = displayName(resolver, raw)
                rawExtension = extensionOf(rawDisplayName)
                rawName = rawDisplayName
                this.raw = open(raw, "r")
                this.sidecar = sidecar?.let { open(it, "r") }
                // "wt" truncates a document that already has content.
                this.output = open(output, "wt")
                this.maxDimension = maxDimension
                this.edits = edits.map(::toEngineEdit).toTypedArray()
                this.sessionKey = sessionKey
                this.workflow = workflow
                this.maskOperation = maskOperation ?: ""
                this.maskPriority = maskPriority
                this.highlightMask = highlightMask
                this.maskDisplay = maskDisplay
                this.focusOperation = focusOperation ?: ""
                this.focusPriority = focusPriority
                this.regionRect = regionRect
                this.regionWidth = regionWidth
                this.retouchScale = retouchScale
                this.embeddedPreview = embeddedPreview
                this.ashiftInput = ashiftInput
                this.ashiftPriority = ashiftPriority
            }
        } catch (t: Throwable) {
            opened.forEach { it.close() }
            throw t
        }
    }

    fun close(request: RenderRequest) {
        listOf(request.raw, request.sidecar, request.output).forEach { it?.close() }
    }

    /**
     * Builds a session info request (no output file) from user-selected content URIs. Close with [closeInfo].
     */
    fun createInfo(
        resolver: ContentResolver,
        raw: Uri,
        sidecar: Uri?,
        sessionKey: String,
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
        pickBox: DoubleArray? = null,
        pickTarget: String? = null,
        targetLightness: Double = 50.0,
        maskGeometryGrid: Int = 0,
        edits: List<SidecarEdit> = emptyList(),
        geometryOperation: String? = null,
        geometryPriority: Int = 0,
        pickPriority: Int = 0,
        pickOperation: String? = null,
        defaultsOperation: String? = null,
        focusOperation: String? = null,
        focusPriority: Int = 0,
        defaultsPriority: Int = 0,
        imageOptions: Boolean = false,
        ashiftPoints: FloatArray? = null,
        ashiftDirection: Int = 0,
        ashiftPriority: Int = 0,
    ): InfoRequest {
        val opened = mutableListOf<ParcelFileDescriptor>()
        try {
            fun open(uri: Uri, mode: String) =
                (resolver.openFileDescriptor(uri, mode) ?: throw FileNotFoundException("Cannot open $uri"))
                    .also { opened += it }
            return InfoRequest().apply {
                protocolVersion = EngineProtocol.VERSION
                requestId = UUID.randomUUID().toString().replace("-", "").take(32)
                val rawDisplayName = displayName(resolver, raw)
                rawExtension = extensionOf(rawDisplayName)
                rawName = rawDisplayName
                this.raw = open(raw, "r")
                this.sidecar = sidecar?.let { open(it, "r") }
                this.sessionKey = sessionKey
                this.workflow = workflow
                this.pickBox = pickBox
                this.pickTarget = pickTarget
                this.targetLightness = targetLightness
                this.maskGeometryGrid = maskGeometryGrid
                this.edits = edits.map(::toEngineEdit).toTypedArray()
                this.geometryOperation = geometryOperation ?: ""
                this.geometryPriority = geometryPriority
                this.pickPriority = pickPriority
                this.pickOperation = pickOperation ?: ""
                this.defaultsOperation = defaultsOperation ?: ""
                this.defaultsPriority = defaultsPriority
                this.focusOperation = focusOperation ?: ""
                this.focusPriority = focusPriority
                this.imageOptions = imageOptions
                this.ashiftPoints = ashiftPoints
                this.ashiftDirection = ashiftDirection
                this.ashiftPriority = ashiftPriority
            }
        } catch (t: Throwable) {
            opened.forEach { it.close() }
            throw t
        }
    }

    fun closeInfo(request: InfoRequest) {
        listOf(request.raw, request.sidecar).forEach { it?.close() }
    }

    /**
     * Builds a sidecar write. The engine reads [openedSidecar], a private copy of exactly the bytes
     * the store opened (so a concurrent change of the original cannot leak in), and writes the
     * candidate into the empty private [staging] file. Close with [close].
     *
     * With `openedSidecar = null` and no edits the engine creates the default sidecar of a RAW that has none.
     */
    fun createSidecarWrite(
        resolver: ContentResolver,
        raw: Uri,
        openedSidecar: File?,
        staging: File,
        edits: List<SidecarEdit>,
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
    ): SidecarRequest {
        val opened = mutableListOf<ParcelFileDescriptor>()
        try {
            fun hold(descriptor: ParcelFileDescriptor) = descriptor.also { opened += it }
            return SidecarRequest().apply {
                protocolVersion = EngineProtocol.VERSION
                requestId = UUID.randomUUID().toString().replace("-", "").take(32)
                val rawDisplayName = displayName(resolver, raw)
                rawExtension = extensionOf(rawDisplayName)
                rawName = rawDisplayName
                this.raw = hold(resolver.openFileDescriptor(raw, "r") ?: throw FileNotFoundException("Cannot open $raw"))
                sidecar = openedSidecar?.let { hold(ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY)) }
                output = hold(
                    ParcelFileDescriptor.open(
                        staging,
                        ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE,
                    ),
                )
                this.edits = edits.map(::toEngineEdit).toTypedArray()
                this.workflow = workflow
            }
        } catch (t: Throwable) {
            opened.forEach { it.close() }
            throw t
        }
    }

    fun close(request: SidecarRequest) {
        listOf(request.raw, request.sidecar, request.output).forEach { it?.close() }
    }

    /**
     * Builds an export of [raw] with [sidecar] (`null`: the default history) into the empty private [staging] file.
     * The expanded file name arrives in the result. Close with [close].
     */
    fun createExport(
        resolver: ContentResolver,
        raw: Uri,
        sidecar: Uri?,
        staging: File,
        options: ExportOptions,
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
    ): ExportRequest {
        val opened = mutableListOf<ParcelFileDescriptor>()
        try {
            fun hold(descriptor: ParcelFileDescriptor?, uri: Any) =
                (descriptor ?: throw FileNotFoundException("Cannot open $uri")).also { opened += it }
            return ExportRequest().apply {
                protocolVersion = EngineProtocol.VERSION
                requestId = UUID.randomUUID().toString().replace("-", "").take(32)
                val rawDisplayName = displayName(resolver, raw)
                rawExtension = extensionOf(rawDisplayName)
                rawName = rawDisplayName
                this.raw = hold(resolver.openFileDescriptor(raw, "r"), raw)
                this.sidecar = sidecar?.let { hold(resolver.openFileDescriptor(it, "r"), it) }
                output = hold(
                    ParcelFileDescriptor.open(
                        staging,
                        ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE,
                    ),
                    staging,
                )
                format = options.format
                settingKeys = options.settings.map { it.first }.toTypedArray()
                settingValues = options.settings.map { it.second }.toTypedArray()
                maxWidth = options.maxWidth
                maxHeight = options.maxHeight
                isScaling = options.isScaling
                scaleFactor = options.scaleFactor
                upscale = options.upscale
                highQuality = options.highQuality
                iccType = options.iccType
                iccIntent = options.iccIntent
                pattern = options.pattern
                this.workflow = workflow
            }
        } catch (t: Throwable) {
            opened.forEach { it.close() }
            throw t
        }
    }

    fun close(request: ExportRequest) {
        listOf(request.raw, request.sidecar, request.output).forEach { it?.close() }
    }

    internal fun toEngineEdit(edit: SidecarEdit) = EngineEdit().apply {
        operation = edit.operation
        priority = edit.priority
        params = edit.params
        enabled = edit.enabled
        name = edit.name
        blend = edit.blend
        masks = edit.masks?.let { forms ->
            Masks.encodeForms(forms).also { tlv ->
                require(tlv.size <= EngineProtocol.MAX_MASK_BYTES) { "mask forms too large for one Binder transaction" }
            }
        }
    }

    /** The decoder is chosen by file name extension, so the engine needs it; invalid names become "raw". */
    internal fun extensionOf(displayName: String?): String {
        val extension = displayName?.substringAfterLast('.', "").orEmpty()
        return if (EngineProtocol.EXTENSION.matches(extension)) extension else "raw"
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? =
        if (uri.scheme == "file") {
            uri.lastPathSegment
        } else {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }
}
