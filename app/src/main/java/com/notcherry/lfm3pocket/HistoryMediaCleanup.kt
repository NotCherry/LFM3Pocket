package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.IOException

/** Deletes only app-owned, temporary photo and voice attachments; never traverses arbitrary cache data. */
object HistoryMediaCleanup {
    @JvmStatic
    fun deleteAttachment(context: Context?, path: String?): Boolean {
        if (path == null || path.isBlank()) return true
        return if (context == null) {
            false
        } else {
            try {
                val file = File(path).canonicalFile
                if (!isManaged(context, file)) {
                    false
                } else {
                    !file.exists() || file.delete()
                }
            } catch (_: IOException) {
                false
            }
        }
    }

    /** Removes transient media left after inference, cancellation, or process death. */
    @JvmStatic
    fun deleteTemporaryAttachments(context: Context): Boolean =
        deleteTemporaryAttachments(context.cacheDir)

    @JvmStatic
    fun deleteTemporaryAttachments(cache: File?): Boolean {
        if (cache == null) return false
        var success = true
        val cached = cache.listFiles()
        if (cached != null) {
            for (file in cached) {
                if (isPhoto(file)) success = delete(file) && success
            }
        }
        success = deleteVoiceDir(File(cache, "recordings")) && success
        success = deleteVoiceDir(File(cache, "voice-actions")) && success
        success = deleteViewDir(File(cache, "view")) && success
        return success
    }

    private fun deleteViewDir(dir: File): Boolean {
        var success = true
        val files = dir.listFiles()
        if (files != null) {
            for (file in files) {
                if (file.isFile) success = delete(file) && success
            }
        }
        if (dir.isDirectory) {
            val remaining = dir.list()
            if (remaining != null && remaining.isEmpty()) success = delete(dir) && success
        }
        return success
    }

    private fun deleteVoiceDir(dir: File): Boolean {
        var success = true
        val audio = dir.listFiles()
        if (audio != null) {
            for (file in audio) {
                if (isVoiceFile(file)) {
                    success = delete(file) && success
                }
            }
        }
        if (dir.isDirectory) {
            val remaining = dir.list()
            if (remaining != null && remaining.isEmpty()) success = delete(dir) && success
        }
        return success
    }

    private fun isVoiceFile(file: File): Boolean {
        if (!file.isFile) return false
        val name = file.name
        return name.startsWith("voice-") || name.endsWith(".partial") || name.endsWith(".wav")
    }

    @Throws(IOException::class)
    private fun isManaged(context: Context, file: File): Boolean {
        val cache = context.cacheDir.canonicalFile
        val parent = file.parentFile?.canonicalFile ?: return false
        return if (parent == cache) {
            isPhoto(file)
        } else {
            val recordings = File(cache, "recordings").canonicalFile
            val name = file.name
            parent == recordings && file.isFile && (name.startsWith("voice-") || name.endsWith(".partial"))
        }
    }

    private fun isPhoto(file: File): Boolean {
        if (!file.isFile) return false
        val name = file.name
        return name.startsWith("photo-") ||
            name.startsWith("camera-") ||
            name.startsWith("pdf-page-") ||
            name.endsWith("-vision.jpg") ||
            name.endsWith("-vision.jpg.partial")
    }

    private fun delete(file: File): Boolean = !file.exists() || file.delete()
}
