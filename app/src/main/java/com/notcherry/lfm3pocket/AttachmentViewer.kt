package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Opens attached photos, rendered PDF pages, audio recordings, and documents using the device's
 * default Android viewer ([Intent.ACTION_VIEW] + [FileProvider]) so Hanami stays lean.
 */
object AttachmentViewer {
    /**
     * Opens an attachment reference in an external Android viewer.
     *
     * @return `null` on success, or a concise user-facing error message on failure.
     */
    @JvmStatic
    fun open(context: Context?, ref: ChatSnapshot.AttachmentRef?): String? {
        if (context == null || ref == null) {
            return "Attachment is no longer available."
        }
        val mime = mimeTypeFor(ref.kind, if (ref.path.isNotEmpty()) ref.path else ref.label)
        if (ref.path.isNotEmpty()) {
            val file = File(ref.path)
            if (file.isFile && file.length() > 0) {
                return openLocalFile(context, file, mime)
            }
        }
        if (ref.sourceUri.isNotEmpty() && ref.sourceUri.startsWith("content:")) {
            try {
                val uri = android.net.Uri.parse(ref.sourceUri)
                val intent = Intent(Intent.ACTION_VIEW)
                intent.setDataAndType(uri, mime)
                intent.addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK,
                )
                context.startActivity(intent)
                return null
            } catch (e: ActivityNotFoundException) {
                return context.getString(R.string.attachment_no_viewer)
            } catch (ignored: SecurityException) {
                // Temporary SAF grant expired — fall through to extracted text fallback if available.
            } catch (ignored: IllegalArgumentException) {
                // Temporary SAF grant expired — fall through to extracted text fallback if available.
            }
        }
        if (ref.fallbackText.isNotEmpty()) {
            val preview = writeFallbackTextFile(context, ref.label, ref.fallbackText)
            if (preview != null) {
                return openLocalFile(context, preview, "text/plain")
            }
        }
        return context.getString(R.string.attachment_unavailable)
    }

    /** Convenience helper for pending composer attachments backed by a local file. */
    @JvmStatic
    fun openFile(context: Context?, path: String?, label: String?, kind: String?): String? =
        open(context, ChatSnapshot.AttachmentRef(kind, label, path, "", ""))

    private fun openLocalFile(context: Context, file: File, mime: String): String? {
        return try {
            val authority = context.packageName + ".fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, file)
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(uri, mime)
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK,
            )
            context.startActivity(intent)
            null
        } catch (e: ActivityNotFoundException) {
            context.getString(R.string.attachment_no_viewer)
        } catch (e: IllegalArgumentException) {
            context.getString(R.string.attachment_unavailable)
        }
    }

    private fun writeFallbackTextFile(context: Context, label: String?, text: String): File? {
        return try {
            val dir = File(context.cacheDir, "view")
            if (!dir.isDirectory && !dir.mkdirs()) return null
            var base = sanitizeFileName(label)
            if (!base.lowercase(Locale.ROOT).endsWith(".txt")) {
                base += ".txt"
            }
            val out = File(dir, base)
            FileOutputStream(out).use { fos ->
                fos.write(text.toByteArray(StandardCharsets.UTF_8))
                fos.fd.sync()
            }
            out
        } catch (ignored: IOException) {
            null
        }
    }

    @JvmStatic
    fun sanitizeFileName(name: String?): String {
        val raw = name?.trim { it <= ' ' } ?: ""
        if (raw.isEmpty()) return "attachment"
        val sb = StringBuilder(minOf(raw.length, 64))
        var i = 0
        while (i < raw.length && sb.length < 64) {
            val c = raw[i]
            if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') {
                sb.append(c)
            } else {
                sb.append('_')
            }
            i++
        }
        val cleaned = sb.toString().replace(Regex("^\\.+"), "")
        return if (cleaned.isEmpty()) "attachment" else cleaned
    }

    @JvmStatic
    fun mimeTypeFor(kind: String?, nameOrPath: String?): String {
        val lower = nameOrPath?.lowercase(Locale.ROOT) ?: ""
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".img")) {
            return "image/jpeg"
        }
        if (lower.endsWith(".png")) return "image/png"
        if (lower.endsWith(".webp")) return "image/webp"
        if (lower.endsWith(".gif")) return "image/gif"
        if (lower.endsWith(".pdf")) return "application/pdf"
        if (lower.endsWith(".wav")) return "audio/wav"
        if (lower.endsWith(".mp3")) return "audio/mpeg"
        if (lower.endsWith(".m4a")) return "audio/mp4"
        if (lower.endsWith(".json")) return "application/json"
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html"
        if (lower.endsWith(".csv")) return "text/csv"
        if (lower.endsWith(".xml")) return "text/xml"
        if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".log") ||
            lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".java") ||
            lower.endsWith(".kt") || lower.endsWith(".py") || lower.endsWith(".js") ||
            lower.endsWith(".ts") || lower.endsWith(".sh") || lower.endsWith(".c") ||
            lower.endsWith(".cpp") || lower.endsWith(".h")
        ) {
            return "text/plain"
        }
        if ("PHOTO".equals(kind, ignoreCase = true)) return "image/*"
        if ("AUDIO".equals(kind, ignoreCase = true)) return "audio/*"
        if ("DOC".equals(kind, ignoreCase = true)) return "text/plain"
        return "*/*"
    }
}
