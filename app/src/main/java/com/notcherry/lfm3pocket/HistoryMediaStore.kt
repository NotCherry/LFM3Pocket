package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Durable copies of chat photo attachments under app-private files.
 * Cache `photo-*` temps stay ephemeral; these survive process death for retry.
 */
object HistoryMediaStore {
    private const val ROOT = "history-media"

    fun interface FilePublisher {
        @Throws(IOException::class)
        fun publish(tmp: File, dest: File)
    }

    /** Copies [sourcePath] into durable storage; returns the new absolute path. */
    @JvmStatic
    @Throws(IOException::class)
    fun persistPhoto(
        context: Context,
        sourcePath: String?,
        conversationId: String?,
        turnId: String?,
    ): String {
        if (sourcePath.isNullOrBlank()) return ""
        val source = File(sourcePath)
        if (!source.isFile) throw IOException("Photo attachment is missing")
        val dir = conversationDir(context, conversationId)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create history media directory")
        }
        val name = (if (turnId.isNullOrBlank()) "photo" else turnId) + ".img"
        val dest = File(dir, name)
        copyFile(source, dest)
        return dest.absolutePath
    }

    @JvmStatic
    fun deleteConversation(context: Context, conversationId: String?): Boolean =
        deleteTree(conversationDir(context, conversationId))

    @JvmStatic
    fun deleteAll(context: Context): Boolean = deleteTree(File(context.filesDir, ROOT))

    private fun conversationDir(context: Context, conversationId: String?): File {
        val safe = conversationId?.replace(Regex("[^a-zA-Z0-9._-]"), "_") ?: "unknown"
        return File(File(context.filesDir, ROOT), safe)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun copyFile(source: File, dest: File) {
        copyFile(source, dest) { tmp, target -> defaultPublish(tmp, target) }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun copyFile(source: File, dest: File, publisher: FilePublisher) {
        val tmp = File(dest.absolutePath + ".partial")
        try {
            FileInputStream(source).channel.use { input ->
                FileOutputStream(tmp).channel.use { out ->
                    val size = input.size()
                    transferAll(input, out, size)
                    out.force(true)
                }
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
        try {
            publisher.publish(tmp, dest)
        } catch (e: IOException) {
            // Preserve the previous destination if publication fails.
            tmp.delete()
            throw IOException("Could not finalize history media file", e)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun transferAll(input: FileChannel, out: FileChannel, size: Long) {
        var copied = 0L
        val buffer = ByteBuffer.allocate(64 * 1024)
        while (copied < size) {
            val transferred = input.transferTo(copied, size - copied, out)
            if (transferred > 0L) {
                copied += transferred
                continue
            }
            // transferTo is allowed to make zero progress. Fall back to an
            // explicit positional read/write rather than spinning forever.
            buffer.clear()
            buffer.limit(minOf(buffer.capacity().toLong(), size - copied).toInt())
            val read = input.read(buffer, copied)
            if (read <= 0) throw IOException("Could not make progress copying history media")
            buffer.flip()
            while (buffer.hasRemaining()) {
                val written = out.write(buffer)
                if (written <= 0) throw IOException("Could not make progress writing history media")
            }
            copied += read
        }
        if (copied != size) throw IOException("History media copy was incomplete")
    }

    @Throws(IOException::class)
    private fun defaultPublish(tmp: File, dest: File) {
        try {
            Files.move(
                tmp.toPath(),
                dest.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (unsupported: AtomicMoveNotSupportedException) {
            Files.move(
                tmp.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun deleteTree(root: File?): Boolean {
        if (root == null || !root.exists()) return true
        var ok = true
        val children = root.listFiles()
        if (children != null) {
            for (child in children) {
                ok = if (child.isDirectory) {
                    deleteTree(child) && ok
                } else {
                    (!child.exists() || child.delete()) && ok
                }
            }
        }
        return (!root.exists() || root.delete()) && ok
    }
}
