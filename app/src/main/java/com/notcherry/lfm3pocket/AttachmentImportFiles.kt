@file:Suppress(
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "MagicNumber",
    "SwallowedException",
    "InstanceOfCheckForException",
    "ThrowsCount",
    "LoopWithTooManyJumpStatements",
)

package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** Pending image attachment; [label] and [caption] coalesce null to empty, as before. */
internal class PendingImage(val path: String?, label: String?, caption: String?) {
    val label: String = label ?: ""
    val caption: String = caption ?: ""
}

/**
 * Background file work for [AttachmentImportCoordinator]: document text extraction, photo
 * copy/preparation, and URI/file helpers. Everything runs on `ioWorker` via the
 * coordinator's begin/end-import busy gating; background bodies catch [Throwable] so an
 * OOM cannot leave the UI permanently busy.
 */
internal class AttachmentImportFiles(
    private val deps: AttachmentImportCoordinator.Deps,
    private val beginImport: () -> AtomicBoolean,
    private val endImport: (AtomicBoolean) -> Unit,
    private val applyPendingMediaOnUi: (String, String, String?) -> Unit,
    private val pendingDocuments: MutableList<ChatSession.Attachment>,
    private val syncPendingDocumentsUi: () -> Unit,
    private val recordTelemetry: (String, Long, String) -> Unit,
    private val importPdfUrisAsImages: (List<Uri>) -> Unit,
) {
    fun importDocumentsAsText(uris: List<Uri>?) {
        if (uris.isNullOrEmpty()) return
        if (pendingDocuments.size + uris.size > DocumentAttachmentReader.MAX_FILES) {
            deps.setChatStatus.accept(
                deps.activity.getString(R.string.status_attach_limit, DocumentAttachmentReader.MAX_FILES),
            )
            return
        }
        val cancellation = beginImport()
        val loadingLabels = ArrayList<String>(uris.size)
        for (uri in uris) {
            val name = displayNameForUri(deps.activity, uri)
            val size = selectedUriSize(deps.activity, uri)
            loadingLabels.add(if (size > 0) "$name (${AttachmentImportCoordinator.formatByteSize(size)})" else name)
        }
        val initialPanel = deps.chatPanel.get()
        if (initialPanel != null) initialPanel.setImportingDocuments(loadingLabels)
        val firstLabel = if (loadingLabels.isEmpty()) "" else loadingLabels[0]
        deps.setChatStatus.accept(
            if (firstLabel.isEmpty()) {
                deps.activity.getString(R.string.importing_document)
            } else {
                "Extracting $firstLabel…"
            },
        )
        deps.ioWorker.execute {
            val imported = ArrayList<ChatSession.Attachment>()
            var error: String? = null
            var scannedPdfUri: Uri? = null
            var scannedPdfName: String? = null
            var pdfCoverage: PdfCoverage? = null
            var cancelled = false
            try {
                for (idx in uris.indices) {
                    val uri = uris[idx]
                    if (deps.isDestroyed.asBoolean || cancellation.get()) {
                        cancelled = true
                        break
                    }
                    var temp: File? = null
                    val startedAt = System.currentTimeMillis()
                    val displayName = displayNameForUri(deps.activity, uri)
                    val mime = deps.activity.contentResolver.getType(uri)
                    val isPdf = DocumentAttachmentReader.isPdfMimeOrName(mime, displayName)
                    val stageTag = if (isPdf) "PDF_IMPORT" else "DOC_IMPORT"
                    try {
                        val size = selectedUriSize(deps.activity, uri)
                        val sizeSuffix = if (size > 0) " (${AttachmentImportCoordinator.formatByteSize(size)})" else ""
                        val progressMsg = "Extracting ${if (isPdf) "PDF" else "file"}: $displayName$sizeSuffix…"
                        deps.activity.runOnUiThread {
                            if (!deps.isDestroyed.asBoolean && !cancellation.get()) {
                                deps.setChatStatus.accept(progressMsg)
                            }
                        }
                        recordTelemetry(stageTag, 0L, "start $displayName$sizeSuffix")
                        val maxBytes: Long = if (isPdf) {
                            DocumentAttachmentReader.MAX_PDF_BYTES.toLong()
                        } else {
                            DocumentAttachmentReader.MAX_TEXT_BYTES.toLong()
                        }
                        if (size >= 0 && size > maxBytes) {
                            error = if (isPdf) {
                                "$displayName: This PDF is too large to attach."
                            } else {
                                "$displayName: This file is too large to attach."
                            }
                            recordTelemetry(
                                stageTag,
                                System.currentTimeMillis() - startedAt,
                                "rejected too_large $displayName$sizeSuffix",
                            )
                            break
                        }
                        val copied = copyUriToCache(
                            deps.activity,
                            uri,
                            "doc-${System.currentTimeMillis()}-${imported.size}.tmp",
                            maxBytes,
                            cancellation,
                            deps.isDestroyed,
                        )
                        temp = copied
                        if (deps.isDestroyed.asBoolean || cancellation.get()) {
                            cancelled = true
                            break
                        }
                        val result = DocumentAttachmentReader.read(copied, displayName, mime, cancellation)
                        if (cancellation.get()) {
                            cancelled = true
                            break
                        }
                        val elapsedMs = System.currentTimeMillis() - startedAt
                        if (!result.isOk()) {
                            error = "${result.displayName}: ${result.error}"
                            if (isPdf && result.noExtractableText) {
                                scannedPdfUri = uri
                                scannedPdfName = result.displayName
                            }
                            recordTelemetry(stageTag, elapsedMs, "error ${result.displayName}: ${result.error}")
                            break
                        }
                        recordTelemetry(
                            stageTag,
                            elapsedMs,
                            "ok ${result.displayName}$sizeSuffix chars=${(result.text ?: "").length}" +
                                " ~${Math.max(1, ((result.text ?: "").length + 3) / 4)}tok",
                        )
                        if (result.coverage?.known == true) pdfCoverage = result.coverage
                        imported.add(
                            ChatSession.Attachment.document(result.displayName, result.text ?: "", uri.toString()),
                        )
                    } catch (e: Throwable) {
                        val elapsedMs = System.currentTimeMillis() - startedAt
                        if (cancellation.get()) {
                            cancelled = true
                            recordTelemetry(stageTag, elapsedMs, "cancelled $displayName")
                            break
                        }
                        val message = if (e is OutOfMemoryError) {
                            "This file is too large to process on this phone."
                        } else {
                            e.message ?: "Could not read this file."
                        }
                        recordTelemetry(stageTag, elapsedMs, "failed $displayName: $message")
                        error = "$displayName: $message"
                        break
                    } finally {
                        temp?.takeIf { it.exists() }?.delete()
                    }
                }
            } finally {
                val importError = error
                val fallbackPdfUri = scannedPdfUri
                val fallbackPdfName = scannedPdfName
                val wasCancelled = cancelled || cancellation.get()
                val ok = imported
                deps.activity.runOnUiThread {
                    endImport(cancellation)
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    val panel = deps.chatPanel.get()
                    if (panel != null) panel.setImportingDocuments(emptyList<String>())
                    if (wasCancelled) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.status_document_import_cancelled))
                    } else if (importError != null) {
                        deps.setChatStatus.accept(importError)
                        if (fallbackPdfUri != null) {
                            StillwaterUi.showDialog(
                                AlertDialog.Builder(deps.activity)
                                    .setTitle(R.string.pdf_no_text_dialog_title)
                                    .setMessage(
                                        deps.activity.getString(
                                            R.string.pdf_no_text_dialog_message,
                                            fallbackPdfName,
                                            PdfPageRenderer.MAX_VISION_PAGES,
                                        ),
                                    )
                                    .setPositiveButton(R.string.pdf_render_as_images_action) { _, _ ->
                                        importPdfUrisAsImages(listOf(fallbackPdfUri))
                                    }
                                    .setNegativeButton(android.R.string.cancel, null),
                            )
                        }
                    } else if (ok.isNotEmpty()) {
                        pendingDocuments.addAll(ok)
                        val coverage = pdfCoverage
                        deps.setChatStatus.accept(
                            if (coverage != null) {
                                coverageStatus(coverage)
                            } else {
                                deps.activity.resources.getQuantityString(
                                    R.plurals.documents_attached_status,
                                    pendingDocuments.size,
                                    pendingDocuments.size,
                                )
                            },
                        )
                    }
                    syncPendingDocumentsUi()
                    deps.updateControls.run()
                }
            }
        }
    }

    /** Localized PDF coverage: pages read, scan pages skipped — never silent. */
    private fun coverageStatus(coverage: PdfCoverage): String {
        val resources = deps.activity.resources
        val read = deps.activity.getString(
            R.string.pdf_coverage_read,
            coverage.readPages,
            coverage.totalPages,
        )
        if (coverage.skippedPages.isEmpty()) return read
        val skipped = resources.getQuantityString(
            R.plurals.pdf_coverage_skipped,
            coverage.skippedPages.size,
            coverage.skippedPages.size,
            coverage.skippedPages.joinToString(", "),
        )
        return "$read $skipped"
    }

    fun copySelectedPhoto(uri: Uri?) {
        val cancellation = beginImport()
        deps.setChatStatus.accept(deps.activity.getString(R.string.importing_photo))
        val prepareSettings = deps.imageSettings.get()
        deps.ioWorker.execute {
            val photo = File(deps.activity.cacheDir, "photo-${System.currentTimeMillis()}.img")
            var preparedCopy: File? = null
            var attachedPath: String? = null
            var attachedCaption: String? = ""
            var failure: String? = null
            var cancelled = false
            try {
                if (deps.isDestroyed.asBoolean || cancellation.get()) {
                    cancelled = true
                } else {
                    val reportedSize = selectedPhotoSize(deps.activity, uri)
                    if (reportedSize != null && reportedSize > ImageAttachmentFiles.MAX_IMAGE_BYTES) {
                        throw IOException("Selected image exceeds the 32 MiB limit.")
                    }
                    val input = deps.activity.contentResolver.openInputStream(
                        uri ?: throw IOException("Could not read the selected photo"),
                    )
                    input.use { stream ->
                        FileOutputStream(photo).use { output ->
                            if (stream == null) throw IOException("Could not read the selected photo")
                            val buffer = ByteArray(64 * 1024)
                            var totalBytes = 0L
                            while (true) {
                                val count = stream.read(buffer)
                                if (count == -1) break
                                if (deps.isDestroyed.asBoolean || cancellation.get()) {
                                    cancelled = true
                                    break
                                }
                                totalBytes += count
                                if (totalBytes > ImageAttachmentFiles.MAX_IMAGE_BYTES) {
                                    throw IOException("Selected image exceeds the 32 MiB limit.")
                                }
                                output.write(buffer, 0, count)
                            }
                            if (!cancelled) output.fd.sync()
                        }
                    }
                    if (!cancelled) {
                        val validationError = ImageAttachmentFiles.validationError(photo)
                        if (validationError != null) throw IOException(validationError)
                        deps.activity.runOnUiThread {
                            if (!deps.isDestroyed.asBoolean && !cancellation.get()) {
                                deps.setChatStatus.accept(deps.activity.getString(R.string.preparing_photo))
                            }
                        }
                        val prepared = ImagePreprocessor.prepare(deps.activity, photo, prepareSettings)
                        preparedCopy = prepared.file
                        if (prepared.prepared && prepared.file != photo) photo.delete()
                        if (deps.isDestroyed.asBoolean || cancellation.get()) {
                            cancelled = true
                        } else {
                            attachedPath = prepared.file.absolutePath
                            attachedCaption = prepared.caption
                        }
                    }
                }
            } catch (e: Throwable) {
                if (cancellation.get()) {
                    cancelled = true
                } else {
                    failure = if (e is OutOfMemoryError) {
                        "Selected image is too large to process on this phone."
                    } else {
                        e.message ?: e.toString()
                    }
                }
            } finally {
                val wasCancelled = cancelled || cancellation.get() || deps.isDestroyed.asBoolean
                if (wasCancelled || failure != null || attachedPath == null) {
                    photo.delete()
                    preparedCopy?.takeIf { it != photo }?.delete()
                }
                val finalPath = if (wasCancelled) null else attachedPath
                val finalCaption = attachedCaption
                val finalError = failure
                deps.activity.runOnUiThread {
                    endImport(cancellation)
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    if (wasCancelled) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.status_photo_import_cancelled))
                        deps.updateControls.run()
                    } else if (finalError != null || finalPath == null) {
                        deps.setChatStatus.accept(
                                deps.activity.getString(R.string.status_photo_import_failed, finalError),
                            )
                        deps.updateControls.run()
                    } else {
                        applyPendingMediaOnUi(finalPath, "photo", finalCaption)
                    }
                }
            }
        }
    }

    fun prepareCapturedPhoto(path: String?) {
        val cancellation = beginImport()
        deps.setChatStatus.accept(deps.activity.getString(R.string.preparing_photo))
        val prepareSettings = deps.imageSettings.get()
        deps.ioWorker.execute {
            val photo = File(path)
            var preparedCopy: File? = null
            var attachedPath: String? = null
            var attachedCaption: String? = ""
            var failure: String? = null
            var cancelled = false
            try {
                if (deps.isDestroyed.asBoolean || cancellation.get()) {
                    cancelled = true
                } else {
                    val validationError = ImageAttachmentFiles.validationError(photo)
                    if (validationError != null) throw IOException(validationError)
                    val prepared = ImagePreprocessor.prepare(deps.activity, photo, prepareSettings)
                    preparedCopy = prepared.file
                    if (prepared.prepared && prepared.file != photo) photo.delete()
                    if (deps.isDestroyed.asBoolean || cancellation.get()) {
                        cancelled = true
                    } else {
                        attachedPath = prepared.file.absolutePath
                        attachedCaption = prepared.caption
                    }
                }
            } catch (e: Throwable) {
                if (cancellation.get()) {
                    cancelled = true
                } else {
                    failure = if (e is OutOfMemoryError) {
                        "Captured photo is too large to process on this phone."
                    } else {
                        e.message ?: e.toString()
                    }
                }
            } finally {
                val wasCancelled = cancelled || cancellation.get() || deps.isDestroyed.asBoolean
                if (wasCancelled || failure != null || attachedPath == null) {
                    preparedCopy?.takeIf { it != photo }?.delete()
                    HistoryMediaCleanup.deleteAttachment(deps.activity, path ?: "")
                }
                val finalPath = if (wasCancelled) null else attachedPath
                val finalCaption = attachedCaption
                val finalError = failure
                deps.activity.runOnUiThread {
                    endImport(cancellation)
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    if (wasCancelled) {
                        deps.setChatStatus.accept(deps.activity.getString(R.string.status_photo_import_cancelled))
                        deps.updateControls.run()
                    } else if (finalError != null || finalPath == null) {
                        deps.setChatStatus.accept(
                                deps.activity.getString(R.string.status_photo_import_failed, finalError),
                            )
                        deps.updateControls.run()
                    } else {
                        applyPendingMediaOnUi(finalPath, "photo", finalCaption)
                    }
                }
            }
        }
    }
}

internal fun selectedUriSize(activity: Activity, uri: Uri?): Long {
    if (uri == null) return -1L
    try {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && !cursor.isNull(column)) return cursor.getLong(column)
            }
        }
    } catch (ignored: Exception) {
    }
    return -1L
}

internal fun displayNameForUri(activity: Activity, uri: Uri?): String {
    try {
        activity.contentResolver.query(
            uri ?: throw IllegalArgumentException("uri is null"),
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && !cursor.isNull(column)) {
                    val name = cursor.getString(column)
                    if (name != null) {
                        val trimmed = name.trim { it <= ' ' }
                        if (trimmed.isNotEmpty()) return trimmed
                    }
                }
            }
        }
    } catch (ignored: Exception) {
    }
    val last = uri?.lastPathSegment
    val trimmedLast = last?.trim { it <= ' ' }
    return if (trimmedLast.isNullOrEmpty()) "document" else trimmedLast
}

@Throws(IOException::class)
internal fun copyUriToCache(
    activity: Activity,
    uri: Uri?,
    name: String,
    maxBytes: Long,
    cancellation: AtomicBoolean?,
    isDestroyed: BooleanSupplier,
): File {
    val out = File(activity.cacheDir, name)
    try {
        val input = activity.contentResolver.openInputStream(
            uri ?: throw IOException("Could not read the selected file."),
        )
        input.use { stream ->
            FileOutputStream(out).use { output ->
                if (stream == null) throw IOException("Could not read the selected file.")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = stream.read(buffer)
                    if (count == -1) break
                    if ((cancellation != null && cancellation.get()) || isDestroyed.asBoolean) {
                        throw IOException("Document import cancelled.")
                    }
                    total += count
                    if (maxBytes > 0 && total > maxBytes) {
                        throw IOException("This file is too large to attach.")
                    }
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        return out
    } catch (e: IOException) {
        out.delete()
        throw e
    }
}

internal fun selectedPhotoSize(activity: Activity, uri: Uri?): Long? {
    if (uri == null) return null
    try {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && !cursor.isNull(column)) return cursor.getLong(column)
            }
        }
    } catch (ignored: Exception) {
        // Some document providers omit size metadata. The bounded stream copy remains authoritative.
    }
    return null
}
