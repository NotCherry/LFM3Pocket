package com.notcherry.lfm3pocket

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Copies one SAF stream into private storage. Selection belongs to the caller after load succeeds. */
class ModelImporter(private val directory: File) {
    fun interface Source {
        @Throws(IOException::class)
        fun open(): InputStream?
    }

    fun interface Progress {
        fun copied(bytes: Long)
    }

    @Throws(IOException::class)
    fun importFile(
        source: Source,
        expectedBytes: Long,
        cancelled: AtomicBoolean,
        progress: Progress,
    ): File {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Cannot create model directory")
        }
        val id = UUID.randomUUID().toString()
        val temporary = File(directory, "$id.partial")
        val destination = File(directory, "$id.gguf")
        try {
            val copied = copyStream(source, temporary, cancelled, progress)
            checkCancelled(cancelled)
            validateImportedFile(temporary, copied, expectedBytes)
            // Same-directory atomic publication never overwrites a loaded model.
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return destination
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    @Throws(IOException::class)
    private fun copyStream(
        source: Source,
        temporary: File,
        cancelled: AtomicBoolean,
        progress: Progress,
    ): Long {
        checkCancelled(cancelled)
        var copied = 0L
        val input = source.open() ?: throw IOException("Cannot read the selected document")
        input.use { stream ->
            FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var count = stream.read(buffer)
                while (count != -1) {
                    checkCancelled(cancelled)
                    output.write(buffer, 0, count)
                    copied += count
                    progress.copied(copied)
                    count = stream.read(buffer)
                }
                output.fd.sync()
            }
        }
        return copied
    }

    @Throws(IOException::class)
    private fun validateImportedFile(temporary: File, copied: Long, expectedBytes: Long) {
        if (expectedBytes >= 0 && copied != expectedBytes) {
            throw IOException("Selected document was truncated or changed during import")
        }
        if (copied < MIN_GGUF_BYTES) {
            throw IOException("File is too small to be an LFM3 GGUF")
        }
        validateGgufHeader(temporary)
    }

    @Throws(IOException::class)
    private fun validateGgufHeader(temporary: File) {
        RandomAccessFile(temporary, "r").use { check ->
            if (check.readInt() != GGUF_MAGIC /* ui-tokens: allow */) {
                throw IOException("Selected document is not GGUF")
            }
            val version = Integer.reverseBytes(check.readInt())
            if (version != 2 && version != 3) {
                throw IOException("Unsupported GGUF version")
            }
        }
    }

    companion object {
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val MIN_GGUF_BYTES = 1024L * 1024L
        private const val GGUF_MAGIC = 0x47475546 // ui-tokens: allow

        @Throws(InterruptedIOException::class)
        private fun checkCancelled(cancelled: AtomicBoolean) {
            if (cancelled.get() || Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Import cancelled")
            }
        }
    }
}
