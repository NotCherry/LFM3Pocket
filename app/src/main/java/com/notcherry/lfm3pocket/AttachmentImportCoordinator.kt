@file:Suppress(
    "LongMethod",
    "LongParameterList",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "MagicNumber",
    "InstanceOfCheckForException",
    "LoopWithTooManyJumpStatements",
)

package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Coordinates photo, camera, audio, and document attachment import, preprocessing,
 * pending-attachment state, and cleanup outside MainActivity (#322).
 *
 * Runs on its own non-inference I/O executor ([Deps.ioWorker]) so slow SAF streams, image
 * preprocessing, or document parsing can never block inference or Cactus STT sends, and
 * supports Stop/Clear cancellation with guaranteed busy-state recovery on any [Throwable].
 */
class AttachmentImportCoordinator(private val deps: Deps) {
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val ioWorker: ExecutorService,
        @JvmField val chatPanel: Supplier<ChatPanel?>,
        @JvmField val imageSettings: Supplier<ImageSettings>,
        @JvmField val isDestroyed: BooleanSupplier,
        @JvmField val recomputeBusy: Runnable,
        @JvmField val setChatStatus: Consumer<CharSequence>,
        @JvmField val updateControls: Runnable,
        @JvmField val telemetry: ProcessingTelemetry?,
    ) {
        constructor(
            activity: Activity,
            ioWorker: ExecutorService,
            chatPanel: Supplier<ChatPanel?>,
            imageSettings: Supplier<ImageSettings>,
            isDestroyed: BooleanSupplier,
            recomputeBusy: Runnable,
            setChatStatus: Consumer<CharSequence>,
            updateControls: Runnable,
        ) : this(
            activity,
            ioWorker,
            chatPanel,
            imageSettings,
            isDestroyed,
            recomputeBusy,
            setChatStatus,
            updateControls,
            null,
        )
    }

    private val activeImports = AtomicInteger()

    @Volatile
    private var importCancellation: AtomicBoolean? = null
    private val pendingImages: MutableList<PendingImage> = ArrayList()
    private var pendingAudioPath = ""
    private val pendingDocuments: MutableList<ChatSession.Attachment> = ArrayList()
    private val files = AttachmentImportFiles(
        deps,
        ::beginImport,
        ::endImport,
        ::applyPendingMediaOnUi,
        pendingDocuments,
        ::syncPendingDocumentsUi,
        ::recordTelemetry,
        ::importPdfUrisAsImages,
    )

    fun isImporting(): Boolean = activeImports.get() > 0

    fun cancelImportIfActive(): Boolean {
        if (!isImporting()) return false
        importCancellation?.set(true)
        deps.setChatStatus.accept(deps.activity.getString(R.string.status_cancelling_attachment_import))
        return true
    }

    fun cancelPendingImportSilently() {
        importCancellation?.set(true)
    }

    private fun beginImport(): AtomicBoolean {
        val cancellation = AtomicBoolean()
        importCancellation = cancellation
        activeImports.incrementAndGet()
        deps.recomputeBusy.run()
        deps.updateControls.run()
        return cancellation
    }

    private fun endImport(cancellation: AtomicBoolean) {
        if (importCancellation === cancellation) importCancellation = null
        val remaining = activeImports.decrementAndGet()
        if (remaining < 0) activeImports.set(0)
        deps.recomputeBusy.run()
    }

    fun importSelectedDocuments(data: Intent?) {
        if (data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                val uri = clip.getItemAt(i).uri
                if (uri != null) uris.add(uri)
            }
        } else if (data.data != null) {
            data.data?.let { uris.add(it) }
        }
        importDocumentUris(uris)
    }

    fun importDocumentUris(uris: List<Uri>?) {
        if (uris.isNullOrEmpty()) return
        val pdfUris = ArrayList<Uri>()
        val textUris = ArrayList<Uri>()
        for (uri in uris) {
            val name = displayNameForUri(deps.activity, uri)
            val mime = deps.activity.contentResolver.getType(uri)
            if (DocumentAttachmentReader.isPdfMimeOrName(mime, name)) {
                pdfUris.add(uri)
            } else {
                textUris.add(uri)
            }
        }
        if (pdfUris.isEmpty()) {
            importDocumentsAsText(uris)
            return
        }
        if (deps.isDestroyed.asBoolean) return
        val pdfLabel = if (pdfUris.size == 1) {
            displayNameForUri(deps.activity, pdfUris[0])
        } else {
            "${pdfUris.size} PDFs"
        }
        StillwaterUi.showDialog(
            AlertDialog.Builder(deps.activity)
                .setTitle(R.string.pdf_mode_dialog_title)
                .setMessage(
                    deps.activity.getString(
                        R.string.pdf_mode_dialog_message,
                        pdfLabel,
                        PdfPageRenderer.MAX_VISION_PAGES,
                    ),
                )
                .setPositiveButton(R.string.pdf_mode_text_only) { _, _ -> importDocumentsAsText(uris) }
                .setNeutralButton(R.string.pdf_mode_as_images) { _, _ ->
                    if (textUris.isNotEmpty()) importDocumentsAsText(textUris)
                    importPdfUrisAsImages(pdfUris)
                }
                .setNegativeButton(android.R.string.cancel, null),
        )
    }

    fun importPdfUrisAsImages(pdfUris: List<Uri>?) {
        if (pdfUris.isNullOrEmpty()) return
        val cancellation = beginImport()
        val prepareSettings = deps.imageSettings.get()
        val firstName = displayNameForUri(deps.activity, pdfUris[0])
        deps.setChatStatus.accept(deps.activity.getString(R.string.pdf_rendering_pages_status, firstName))
        deps.ioWorker.execute {
            val renderedImages = ArrayList<PendingImage>()
            var totalPdfPages = 0
            var anyTruncated = false
            var error: String? = null
            var cancelled = false
            try {
                var remainingSlots = PdfPageRenderer.MAX_VISION_PAGES
                for (uri in pdfUris) {
                    if (deps.isDestroyed.asBoolean || cancellation.get()) {
                        cancelled = true
                        break
                    }
                    if (remainingSlots <= 0) {
                        anyTruncated = true
                        break
                    }
                    val displayName = displayNameForUri(deps.activity, uri)
                    val startedAt = System.currentTimeMillis()
                    var temp: File? = null
                    try {
                        val size = selectedUriSize(deps.activity, uri)
                        if (size >= 0 && size > DocumentAttachmentReader.MAX_PDF_BYTES) {
                            error = "$displayName: This PDF is too large to attach."
                            break
                        }
                        val copied = copyUriToCache(
                            deps.activity,
                            uri,
                            "pdf-render-${System.currentTimeMillis()}.pdf",
                            DocumentAttachmentReader.MAX_PDF_BYTES.toLong(),
                            cancellation,
                            deps.isDestroyed,
                        )
                        temp = copied
                        if (deps.isDestroyed.asBoolean || cancellation.get()) {
                            cancelled = true
                            break
                        }
                        val res = PdfPageRenderer.renderPages(
                            deps.activity,
                            copied,
                            displayName,
                            prepareSettings,
                            remainingSlots,
                            cancellation,
                        )
                        if (cancellation.get()) {
                            cancelled = true
                            break
                        }
                        val elapsedMs = System.currentTimeMillis() - startedAt
                        if (!res.isOk()) {
                            error = "$displayName: ${res.error}"
                            recordTelemetry("PDF_VISION", elapsedMs, "error $displayName: ${res.error}")
                            break
                        }
                        totalPdfPages += res.totalPages
                        if (res.truncated) anyTruncated = true
                        for (page in res.pages) {
                            renderedImages.add(PendingImage(page.file.absolutePath, page.label, page.caption))
                            remainingSlots--
                        }
                        recordTelemetry(
                            "PDF_VISION",
                            elapsedMs,
                            "ok $displayName pages=${res.pages.size}/${res.totalPages}",
                        )
                    } catch (e: Throwable) {
                        if (cancellation.get()) {
                            cancelled = true
                            break
                        }
                        val msg = if (e is OutOfMemoryError) {
                            "This PDF is too large to render on this phone."
                        } else {
                            e.message ?: "Could not render this PDF."
                        }
                        error = "$displayName: $msg"
                        break
                    } finally {
                        temp?.takeIf { it.exists() }?.delete()
                    }
                }
            } finally {
                val wasCancelled = cancelled || cancellation.get() || deps.isDestroyed.asBoolean
                val finalError = error
                val finalTotalPages = totalPdfPages
                val finalTruncated = anyTruncated
                if (wasCancelled || finalError != null || renderedImages.isEmpty()) {
                    for (img in renderedImages) {
                        HistoryMediaCleanup.deleteAttachment(deps.activity, img.path ?: "")
                    }
                    renderedImages.clear()
                }
                deps.activity.runOnUiThread {
                    endImport(cancellation)
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    if (wasCancelled) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.status_pdf_import_cancelled))
                    } else if (finalError != null) {
                        deps.setChatStatus.accept(finalError)
                    } else if (renderedImages.isNotEmpty()) {
                        replacePendingImagesOnUi(renderedImages)
                        if (finalTruncated && finalTotalPages > renderedImages.size) {
                            deps.setChatStatus.accept(
                                deps.activity.getString(
                                    R.string.pdf_images_truncated_status,
                                    renderedImages.size,
                                    finalTotalPages,
                                ),
                            )
                        } else {
                            deps.setChatStatus.accept(
                                deps.activity.resources.getQuantityString(
                                    R.plurals.pdf_images_attached_status,
                                    renderedImages.size,
                                    renderedImages.size,
                                ),
                            )
                        }
                    }
                    deps.updateControls.run()
                }
            }
        }
    }

    private fun importDocumentsAsText(uris: List<Uri>?) {
        files.importDocumentsAsText(uris)
    }

    fun copySelectedPhoto(uri: Uri?) {
        files.copySelectedPhoto(uri)
    }

    fun prepareCapturedPhoto(path: String?) {
        files.prepareCapturedPhoto(path)
    }

    fun onCompletedRecordingAudio(completed: File) {
        if (pendingAudioPath.isNotEmpty()) {
            HistoryMediaCleanup.deleteAttachment(deps.activity, pendingAudioPath)
        }
        pendingAudioPath = completed.absolutePath
        syncPendingAudioUi()
    }

    fun buildPendingAttachments(): MutableList<ChatSession.Attachment> {
        val attachments = ArrayList<ChatSession.Attachment>()
        for (img in pendingImages) {
            val path = img.path
            if (!path.isNullOrEmpty()) {
                attachments.add(ChatSession.Attachment.photo(path, img.label))
            }
        }
        if (pendingAudioPath.isNotEmpty()) {
            attachments.add(
                ChatSession.Attachment(pendingAudioPath, ChatSession.AttachmentKind.VOICE_RECORDING),
            )
        }
        if (pendingDocuments.isNotEmpty()) attachments.addAll(pendingDocuments)
        return attachments
    }

    fun clearPendingAfterSubmit() {
        pendingImages.clear()
        pendingAudioPath = ""
        pendingDocuments.clear()
        val panel = deps.chatPanel.get()
        if (panel != null) {
            panel.clearImageAttachment()
            panel.clearAudioAttachment()
            panel.clearDocumentAttachments()
        }
    }

    fun clearPendingForRetry() {
        pendingImages.clear()
        pendingAudioPath = ""
        clearPendingDocuments()
        val panel = deps.chatPanel.get()
        if (panel != null) {
            panel.clearImageAttachment()
            panel.clearAudioAttachment()
        }
    }

    fun clearAndDeletePending(clearPanel: Boolean) {
        for (img in pendingImages) {
            HistoryMediaCleanup.deleteAttachment(deps.activity, img.path ?: "")
        }
        HistoryMediaCleanup.deleteAttachment(deps.activity, pendingAudioPath)
        pendingImages.clear()
        pendingAudioPath = ""
        pendingDocuments.clear()
        if (clearPanel) {
            val panel = deps.chatPanel.get()
            if (panel != null) {
                panel.clearImageAttachment()
                panel.clearAudioAttachment()
                panel.clearDocumentAttachments()
            }
        }
    }

    fun pendingMediaPathForTest(): String? {
        if (pendingAudioPath.isNotEmpty()) return pendingAudioPath
        return if (pendingImages.isEmpty()) "" else pendingImages[0].path
    }

    fun pendingMediaPathsForTest(): Array<String> {
        val paths = ArrayList<String>(pendingImages.size + 1)
        for (img in pendingImages) {
            val path = img.path
            if (!path.isNullOrEmpty()) paths.add(path)
        }
        if (pendingAudioPath.isNotEmpty()) paths.add(pendingAudioPath)
        return paths.toTypedArray()
    }

    private fun removePendingDocument(index: Int) {
        if (index < 0 || index >= pendingDocuments.size) return
        pendingDocuments.removeAt(index)
        syncPendingDocumentsUi()
        if (pendingDocuments.isEmpty()) {
            deps.setChatStatus.accept(deps.activity.getString(R.string.status_document_removed))
        } else {
            deps.setChatStatus.accept(
                deps.activity.resources.getQuantityString(
                    R.plurals.documents_attached_status,
                    pendingDocuments.size,
                    pendingDocuments.size,
                ),
            )
        }
        deps.updateControls.run()
    }

    private fun openPendingDocument(index: Int) {
        if (index < 0 || index >= pendingDocuments.size) return
        val doc = pendingDocuments[index]
        val err = AttachmentViewer.open(
            deps.activity,
            ChatSnapshot.AttachmentRef("DOC", doc.displayName, "", doc.sourceUri, doc.extractedText),
        )
        if (!err.isNullOrEmpty()) deps.setChatStatus.accept(err)
    }

    private fun syncPendingDocumentsUi() {
        val panel = deps.chatPanel.get() ?: return
        if (pendingDocuments.isEmpty()) {
            panel.clearDocumentAttachments()
            return
        }
        val names = ArrayList<String>(pendingDocuments.size)
        for (doc in pendingDocuments) names.add(formatDocChipLabel(doc))
        panel.setDocumentAttachments(names, this::removePendingDocument, this::openPendingDocument)
    }

    private fun syncPendingImagesUi() {
        val panel = deps.chatPanel.get() ?: return
        if (pendingImages.isEmpty()) {
            panel.clearImageAttachment()
            return
        }
        val items = ArrayList<ChatPanel.ImageItem>(pendingImages.size)
        for (img in pendingImages) {
            val p = img.path ?: ""
            val lbl = img.label.ifEmpty { "Photo" }
            items.add(
                ChatPanel.ImageItem(
                    p,
                    img.label,
                    img.caption,
                    { removePendingImage(p) },
                    {
                        val err = AttachmentViewer.openFile(deps.activity, p, lbl, "PHOTO")
                        if (!err.isNullOrEmpty()) deps.setChatStatus.accept(err)
                    },
                ),
            )
        }
        panel.setImageAttachments(items)
    }

    private fun replacePendingImagesOnUi(next: List<PendingImage>) {
        for (old in pendingImages) {
            var kept = false
            for (candidate in next) {
                if (old.path == candidate.path) {
                    kept = true
                    break
                }
            }
            if (!kept) HistoryMediaCleanup.deleteAttachment(deps.activity, old.path ?: "")
        }
        pendingImages.clear()
        pendingImages.addAll(next)
        syncPendingImagesUi()
    }

    private fun recordTelemetry(stage: String, durationMs: Long, detail: String) {
        deps.telemetry?.record(stage, durationMs, detail)
    }

    private fun syncPendingAudioUi() {
        val panel = deps.chatPanel.get() ?: return
        if (pendingAudioPath.isEmpty()) {
            panel.clearAudioAttachment()
            return
        }
        val path = pendingAudioPath
        val baseLabel = deps.activity.getString(R.string.voice_recording_attached_label)
        val label = formatAudioChipLabel(baseLabel, File(path).length())
        panel.setAudioAttachment(label, this::removePendingAudio) {
            val err = AttachmentViewer.openFile(deps.activity, path, baseLabel, "AUDIO")
            if (!err.isNullOrEmpty()) deps.setChatStatus.accept(err)
        }
    }

    private fun removePendingAudio() {
        if (pendingAudioPath.isEmpty()) return
        HistoryMediaCleanup.deleteAttachment(deps.activity, pendingAudioPath)
        pendingAudioPath = ""
        syncPendingAudioUi()
        deps.setChatStatus.accept(deps.activity.getString(R.string.voice_recording_removed_status))
        deps.updateControls.run()
    }

    private fun clearPendingDocuments() {
        pendingDocuments.clear()
        val panel = deps.chatPanel.get()
        if (panel != null) panel.clearDocumentAttachments()
    }

    private fun applyPendingMediaOnUi(path: String, kind: String, caption: String?) {
        if (kind == "photo") {
            replacePendingImagesOnUi(listOf(PendingImage(path, "", caption)))
        } else {
            if (pendingAudioPath.isNotEmpty() && pendingAudioPath != path) {
                HistoryMediaCleanup.deleteAttachment(deps.activity, pendingAudioPath)
            }
            pendingAudioPath = path
            syncPendingAudioUi()
        }
        deps.setChatStatus.accept(
            if (kind == "photo") {
                deps.activity.getString(R.string.photo_attached_status)
            } else {
                "$kind attached. Add a question and press Send."
            },
        )
        deps.updateControls.run()
    }

    private fun removePendingImage(expectedPath: String?) {
        var removedIdx = -1
        for (i in pendingImages.indices) {
            if (expectedPath == pendingImages[i].path) {
                removedIdx = i
                break
            }
        }
        if (removedIdx < 0) return
        HistoryMediaCleanup.deleteAttachment(deps.activity, expectedPath ?: "")
        pendingImages.removeAt(removedIdx)
        syncPendingImagesUi()
        deps.setChatStatus.accept(
            if (pendingImages.isEmpty()) {
                deps.activity.getString(R.string.status_photo_removed)
            } else {
                deps.activity.resources.getQuantityString(
                    R.plurals.pdf_images_attached_status,
                    pendingImages.size,
                    pendingImages.size,
                )
            },
        )
        deps.updateControls.run()
    }

    companion object {
        @JvmStatic
        fun formatByteSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            if (bytes < 1024L * 1024L) return String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0)
            return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
        }

        @JvmStatic
        fun formatDocChipLabel(doc: ChatSession.Attachment?): String {
            if (doc == null) return ""
            val chars = doc.extractedText?.length ?: 0
            if (chars <= 0) return doc.displayName ?: ""
            val approxTokens = Math.max(1, (chars + 3) / 4)
            val charPart = if (chars >= 1000) {
                String.format(Locale.US, "%.1fk chars", chars / 1000.0)
            } else {
                "$chars chars"
            }
            val tokPart = if (approxTokens >= 1000) {
                String.format(Locale.US, "~%.1fk tok", approxTokens / 1000.0)
            } else {
                "~$approxTokens tok"
            }
            return "${doc.displayName} · $charPart ($tokPart)"
        }

        @JvmStatic
        fun formatAudioChipLabel(baseLabel: String?, wavBytes: Long): String {
            val trimmed = baseLabel?.trim { it <= ' ' }
            val label = if (trimmed.isNullOrEmpty()) "Voice recording" else trimmed
            val pcmBytes = wavBytes - 44L
            if (pcmBytes <= 0L) return label
            val seconds = Math.max(1L, Math.round(pcmBytes / 32000.0))
            if (seconds < 60L) return "$label · ${seconds}s"
            val mins = seconds / 60L
            val rem = seconds % 60L
            return if (rem == 0L) "$label · ${mins}m" else "$label · ${mins}m ${rem}s"
        }
    }
}
