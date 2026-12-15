package com.notcherry.lfm3pocket

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/** On-disk layout for optional tiny-voca assets (not shipped in APK). */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught", "SwallowedException")
class TinyVocaPackStore(private val root: File) {
    private val marker: File = File(root, ".pack-complete")

    constructor(context: Context) : this(File(context.filesDir, "tiny-voca"))

    @JvmName("root")
    internal fun root(): File = root

    @JvmName("stagingDir")
    internal fun stagingDir(): File = File(root, ".staging")

    @JvmName("discardStaging")
    internal fun discardStaging() {
        deleteTree(stagingDir())
    }

    @JvmName("onnxModel")
    internal fun onnxModel(): File = File(root, "onnx/model.onnx")

    @JvmName("phonemizerDir")
    internal fun phonemizerDir(): File = File(root, "phonemizer")

    @JvmName("configFile")
    internal fun configFile(): File = File(root, "config.json")

    fun isReady(): Boolean =
        marker.isFile &&
            storedRevision() == TinyVocaPackManifest.HF_REVISION &&
            onnxModel().isFile && onnxModel().length() > 1_000_000L &&
            configFile().isFile &&
            phonemizerDir().isDirectory &&
            File(phonemizerDir(), "lexicon.tsv").isFile &&
            File(phonemizerDir(), "g2p.npz").isFile

    fun storedRevision(): String {
        val revision = File(root, ".revision")
        if (!revision.isFile) return ""
        return try {
            BufferedReader(
                InputStreamReader(FileInputStream(revision), StandardCharsets.UTF_8),
            ).use { reader ->
                val line = reader.readLine()
                line?.trim { it <= ' ' } ?: ""
            }
        } catch (failed: Exception) {
            ""
        }
    }

    fun readConfig(): JSONObject {
        if (!configFile().isFile) return JSONObject()
        return try {
            BufferedReader(
                InputStreamReader(FileInputStream(configFile()), StandardCharsets.UTF_8),
            ).use { reader ->
                val json = StringBuilder()
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    json.append(line).append('\n')
                }
                JSONObject(json.toString())
            }
        } catch (failed: Exception) {
            JSONObject()
        }
    }

    fun markComplete() {
        root.mkdirs()
        try {
            FileOutputStream(File(root, ".revision")).use { revision ->
                revision.write(TinyVocaPackManifest.HF_REVISION.toByteArray(StandardCharsets.UTF_8))
                if (!marker.exists()) marker.createNewFile()
            }
        } catch (ignored: Exception) {
            // Parity with the Java version: marker failures are swallowed.
        }
    }

    fun clear() {
        deleteTree(root)
    }

    companion object {
        const val HF_REPO: String = TinyVocaPackManifest.HF_REPO
        const val HF_BASE: String = TinyVocaPackManifest.HF_BASE

        @JvmStatic
        internal fun deleteTree(file: File?) {
            if (file == null || !file.exists()) return
            if (file.isDirectory) {
                val kids = file.listFiles()
                if (kids != null) {
                    for (kid in kids) deleteTree(kid)
                }
            }
            file.delete()
        }
    }
}
