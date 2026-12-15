package com.notcherry.lfm3pocket

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Abstraction over a GGUF file source: either a private filesystem path or an already-open
 * SAF [ExternalModelStore.Opened] descriptor. Avoids reopening `/proc/self/fd/N` by path.
 */
class ModelFileSource private constructor(
    path: String?,
    @JvmField val external: ExternalModelStore.Opened?,
) {
    @JvmField
    val path: String = path ?: ""

    val isEmpty: Boolean
        get() = external == null && path.isEmpty()

    val isExternal: Boolean
        get() = external != null

    fun fd(): Int = external?.fd ?: -1

    fun sizeBytes(): Long =
        when {
            external != null -> external.statSize()
            path.isEmpty() -> -1L
            else -> {
                val file = File(path)
                if (file.isFile) file.length() else -1L
            }
        }

    @Throws(IOException::class)
    fun inspectSummary(): GgufSelection.MetadataSummary? {
        var out: GgufSelection.MetadataSummary? = null
        withChannel(this) { channel -> out = GgufSelection.inspectSummary(channel) }
        return out
    }

    @Suppress("TooGenericExceptionCaught")
    fun safeInspectSummary(): GgufSelection.MetadataSummary? =
        try {
            if (isEmpty) null else inspectSummary()
        } catch (_: Exception) {
            null
        }

    private fun interface ChannelConsumer {
        @Throws(IOException::class)
        fun accept(channel: FileChannel)
    }

    companion object {
        @JvmStatic
        fun localFile(path: String?): ModelFileSource = ModelFileSource(path, null)

        @JvmStatic
        fun external(opened: ExternalModelStore.Opened?): ModelFileSource =
            if (opened == null) ModelFileSource("", null) else ModelFileSource(opened.path, opened)

        @JvmStatic
        @Throws(IOException::class)
        fun validatePair(model: ModelFileSource?, projector: ModelFileSource?) {
            withChannel(model) { modelCh ->
                if (projector == null || projector.isEmpty) {
                    GgufSelection.validate(modelCh, null)
                } else {
                    withChannel(projector) { projCh -> GgufSelection.validate(modelCh, projCh) }
                }
            }
        }

        @Throws(IOException::class)
        private fun withChannel(source: ModelFileSource?, consumer: ChannelConsumer) {
            if (source == null || source.isEmpty) {
                throw IOException("Selected GGUF is missing or unreadable")
            }
            val ext = source.external
            if (ext != null) {
                ext.openDupInputStream().use { input ->
                    consumer.accept(input.channel)
                }
                return
            }
            val file = File(source.path)
            if (!file.isFile) {
                throw IOException("Selected GGUF is missing or unreadable")
            }
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                consumer.accept(channel)
            }
        }
    }
}
