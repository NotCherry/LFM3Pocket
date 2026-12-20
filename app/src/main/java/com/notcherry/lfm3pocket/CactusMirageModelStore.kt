package com.notcherry.lfm3pocket

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/** On-disk location for the optional in-app downloaded Cactus Mirage vision model (not shipped in APK). */
@Suppress("TooGenericExceptionCaught", "SwallowedException")
class CactusMirageModelStore(
    private val appContext: Context?,
    private val dir: File,
) {
    private val modelFile: File = File(dir, CactusMirageModelManifest.FILE_NAME)
    private val marker: File = File(dir, ".mirage-download-complete")
    private val revisionFile: File = File(dir, ".mirage-download-revision")

    constructor(context: Context) : this(
        context.applicationContext,
        File(context.filesDir, "cactus"),
    )

    /** Package-visible for JVM contract tests (no Android Context). */
    constructor(dir: File) : this(null, dir)

    @JvmName("directory")
    internal fun directory(): File = dir

    fun modelFile(): File = modelFile

    @JvmName("partialFile")
    internal fun partialFile(): File =
        File(dir, CactusMirageModelManifest.FILE_NAME + ".partial")

    /** Removes only a failed in-flight download, preserving any verified model on disk. */
    @JvmName("discardPartial")
    internal fun discardPartial() {
        deleteFile(partialFile())
    }

    /** Records the verified in-app model path for Mirage perception (application context). */
    @JvmName("persistDownloadedModelSelection")
    internal fun persistDownloadedModelSelection() {
        val context = appContext ?: return
        RuntimePreferences(context).setCactusMirageModelPath(modelFile.absolutePath)
    }

    fun isReady(): Boolean =
        marker.isFile &&
            CactusMirageModelManifest.HF_REVISION == storedRevision() &&
            modelFile.isFile &&
            modelFile.length() > 1_000_000L

    fun storedRevision(): String {
        if (!revisionFile.isFile) return ""
        return try {
            BufferedReader(
                InputStreamReader(FileInputStream(revisionFile), StandardCharsets.UTF_8),
            ).use { reader ->
                val line = reader.readLine()
                line?.trim { it <= ' ' } ?: ""
            }
        } catch (failed: Exception) {
            ""
        }
    }

    @Throws(IOException::class)
    fun markComplete() {
        dir.mkdirs()
        FileOutputStream(revisionFile).use { revision ->
            revision.write(CactusMirageModelManifest.HF_REVISION.toByteArray(StandardCharsets.UTF_8))
            revision.flush()
        }
        if (!marker.exists() && !marker.createNewFile()) {
            throw IOException("Could not create Mirage download marker")
        }
    }

    /** Deletes the managed in-app download artifacts without touching other user-provided files. */
    fun clear() {
        deleteFile(marker)
        deleteFile(revisionFile)
        deleteFile(modelFile)
    }

    companion object {
        private const val TAG = "CactusMirageModelStore"

        private fun deleteFile(file: File?) {
            if (file == null || !file.exists() || file.isDirectory) return
            if (!file.delete()) Log.w(TAG, "Could not delete " + file.absolutePath)
        }
    }
}
