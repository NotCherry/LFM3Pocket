@file:Suppress(
    "TooGenericExceptionCaught",
    "MagicNumber",
    "SwallowedException",
    "NestedBlockDepth",
)

package com.notcherry.lfm3pocket

import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Whistle/tstt voice-model import half of [ModelImportCoordinator].
 * Runs on the inference worker like the GGUF import paths; catches
 * [Throwable] so OOM cannot strand the busy state.
 */
internal class ModelImportVoiceFiles(
    private val deps: ModelImportCoordinator.Deps,
    private val beginOp: () -> Unit,
    private val endOp: () -> Unit,
) {
    fun importWhistleModel(uri: Uri?) {
        if (deps.isBusy.asBoolean) return
        beginOp()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model))
        deps.worker.execute {
            var dest: File? = null
            try {
                val name = pickedDisplayName(uri, "whistle.cact")
                val dir = File(deps.activity.filesDir, "cactus")
                if (!dir.isDirectory && !dir.mkdirs()) {
                    throw IOException("Cannot create Cactus model directory")
                }
                dest = File(dir, name)
                copyPickedTo(uri, File(dir, "$name.partial"), dest)
                val saved = dest
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    CactusWhistleBridge.resetLoadedModel()
                    RuntimePreferences(deps.activity)
                        .setCactusWhistleModelPath(saved.absolutePath)
                    deps.runtime.refreshVoiceAvailability()
                    deps.onWhistleImported.run()
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_whistle_model_selected, saved.name),
                    )
                    deps.updateControls.run()
                }
            } catch (e: Throwable) {
                dest?.delete()
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_whistle_import_failed, message),
                    )
                    deps.updateControls.run()
                }
            }
        }
    }

    fun importMirageModel(uri: Uri?) {
        if (deps.isBusy.asBoolean) return
        beginOp()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model))
        deps.worker.execute {
            var dest: File? = null
            try {
                val name = pickedDisplayName(uri, "mirage.cact")
                val dir = File(deps.activity.filesDir, "cactus")
                if (!dir.isDirectory && !dir.mkdirs()) {
                    throw IOException("Cannot create Cactus model directory")
                }
                dest = File(dir, name)
                copyPickedTo(uri, File(dir, "$name.partial"), dest)
                val saved = dest
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    CactusMirageBridge.resetLoadedModel()
                    RuntimePreferences(deps.activity)
                        .setCactusMirageModelPath(saved.absolutePath)
                    deps.runtime.refreshVoiceAvailability()
                    deps.onWhistleImported.run()
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_mirage_model_selected, saved.name),
                    )
                    deps.updateControls.run()
                }
            } catch (e: Throwable) {
                dest?.delete()
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_mirage_import_failed, message),
                    )
                    deps.updateControls.run()
                }
            }
        }
    }

    fun importTsttModel(uri: Uri?) {
        if (deps.isBusy.asBoolean) return
        beginOp()
        deps.updateControls.run()
        deps.setChatStatus.accept(deps.activity.getString(R.string.opening_external_model))
        deps.worker.execute {
            var dest: File? = null
            try {
                val name = pickedDisplayName(uri, "model.tstt")
                val dir = File(deps.activity.filesDir, "tstt")
                if (!dir.isDirectory && !dir.mkdirs()) {
                    throw IOException("Cannot create tstt model directory")
                }
                dest = File(dir, name)
                copyPickedTo(uri, File(dir, "$name.partial"), dest, beforeMove = {
                    TsttBridge.resetLoadedModel()
                })
                val saved = dest
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    TsttBridge.resetLoadedModel()
                    RuntimePreferences(deps.activity).setTsttModelPath(saved.absolutePath)
                    deps.runtime.refreshVoiceAvailability()
                    deps.onWhistleImported.run()
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_tstt_model_selected, saved.name),
                    )
                    deps.updateControls.run()
                }
            } catch (e: Throwable) {
                dest?.delete()
                val message = e.message ?: e.toString()
                deps.activity.runOnUiThread {
                    endOp()
                    if (deps.isDestroyed.asBoolean) return@runOnUiThread
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.status_tstt_import_failed, message),
                    )
                    deps.updateControls.run()
                }
            }
        }
    }

    private fun pickedDisplayName(uri: Uri?, fallback: String): String {
        var name = fallback
        try {
            deps.activity.contentResolver.query(
                uri ?: throw IllegalArgumentException("uri is null"),
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    val display = cursor.getString(0)
                    if (display != null && display.trim { it <= ' ' }.isNotEmpty()) {
                        name = File(display.trim { it <= ' ' }).name
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return name
    }

    @Throws(IOException::class)
    private fun copyPickedTo(
        uri: Uri?,
        temp: File,
        dest: File,
        beforeMove: () -> Unit = {},
    ) {
        val input = deps.activity.contentResolver.openInputStream(
            uri ?: throw IOException("Cannot read the selected document"),
        )
        input.use { stream ->
            FileOutputStream(temp).use { out ->
                if (stream == null) throw IOException("Cannot read the selected document")
                val buffer = ByteArray(1024 * 64)
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                }
                out.fd.sync()
            }
        }
        beforeMove()
        Files.move(
            temp.toPath(),
            dest.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }
}
