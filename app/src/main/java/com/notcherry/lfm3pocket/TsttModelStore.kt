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

/** On-disk location for the optional in-app downloaded tstt model (not shipped in APK). */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught", "SwallowedException")
class TsttModelStore(
    private val appContext: Context?,
    private val dir: File,
) {
    private val marker: File = File(dir, ".tstt-download-complete")
    private val revisionFile: File = File(dir, ".tstt-download-revision")

    constructor(context: Context) : this(
        context.applicationContext,
        File(context.filesDir, "tstt"),
    )

    /** Package-visible for JVM contract tests (no Android Context). */
    constructor(dir: File) : this(null, dir)

    @JvmName("directory")
    internal fun directory(): File = dir

    fun modelFile(variant: TsttModelManifest.Variant?): File {
        val v = variant ?: TsttModelManifest.Variant.TINY
        return File(dir, v.fileName)
    }

    @JvmName("partialFile")
    internal fun partialFile(variant: TsttModelManifest.Variant?): File {
        val v = variant ?: TsttModelManifest.Variant.TINY
        return File(dir, v.fileName + ".partial")
    }

    /** Removes only a failed in-flight download, preserving any verified model on disk. */
    @JvmName("discardPartial")
    internal fun discardPartial(variant: TsttModelManifest.Variant?) {
        deleteFile(partialFile(variant))
    }

    /** Records the verified in-app model path and variant for speech STT (application context). */
    @JvmName("persistDownloadedModelSelection")
    internal fun persistDownloadedModelSelection(variant: TsttModelManifest.Variant?) {
        val context = appContext ?: return
        val v = variant ?: TsttModelManifest.Variant.TINY
        val prefs = RuntimePreferences(context)
        prefs.setTsttModelVariant(v)
        prefs.setTsttModelPath(modelFile(v).absolutePath)
    }

    fun isReady(variant: TsttModelManifest.Variant?): Boolean {
        val v = variant ?: TsttModelManifest.Variant.TINY
        val file = modelFile(v)
        return marker.isFile &&
            v.revisionPin() == storedRevision() &&
            file.isFile &&
            file.length() > 1_000_000L
    }

    fun readyModelFile(): File? {
        for (v in TsttModelManifest.Variant.entries) {
            if (isReady(v)) return modelFile(v)
        }
        return null
    }

    fun isAnyReady(): Boolean = readyModelFile() != null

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
    fun markComplete(variant: TsttModelManifest.Variant?) {
        val v = variant ?: TsttModelManifest.Variant.TINY
        dir.mkdirs()
        // Remove the other managed variant file so we do not leak 116 MB on disk when switching.
        for (other in TsttModelManifest.Variant.entries) {
            if (other != v) deleteFile(modelFile(other))
        }
        FileOutputStream(revisionFile).use { revision ->
            revision.write(v.revisionPin().toByteArray(StandardCharsets.UTF_8))
            revision.flush()
        }
        if (!marker.exists() && !marker.createNewFile()) {
            throw IOException("Could not create tstt download marker")
        }
    }

    /** Deletes the managed in-app download artifacts without touching other user-provided files. */
    fun clear() {
        deleteFile(marker)
        deleteFile(revisionFile)
        for (v in TsttModelManifest.Variant.entries) {
            deleteFile(modelFile(v))
            deleteFile(partialFile(v))
        }
    }

    companion object {
        private const val TAG = "TsttModelStore"

        private fun deleteFile(file: File?) {
            if (file == null || !file.exists() || file.isDirectory) return
            if (!file.delete()) Log.w(TAG, "Could not delete " + file.absolutePath)
        }
    }
}
