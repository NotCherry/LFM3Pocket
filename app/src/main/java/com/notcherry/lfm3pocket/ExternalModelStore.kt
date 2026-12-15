@file:Suppress(
    "CyclomaticComplexMethod",
    "NestedBlockDepth",
    "TooManyFunctions",
    "ComplexCondition",
    "EmptyFunctionBlock",
    "FunctionParameterNaming",
    "ReturnCount",
    "ThrowsCount",
    "LoopWithTooManyJumpStatements",
) // mechanical conversion, pre-existing complexity

package com.notcherry.lfm3pocket

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Remembers SAF document URIs for GGUF files and opens them as readable file
 * descriptors so llama.cpp can mmap directly via {@code dup(fd)} / {@code fdopen}
 * without copying into private storage or reopening {@code /proc/self/fd/N}.
 */
class ExternalModelStore {
    class Entry(
        @JvmField val uri: String,
        @JvmField val displayName: String,
        @JvmField val projector: Boolean
    )

    class Opened internal constructor(
        @JvmField val path: String,
        @JvmField val displayName: String,
        @JvmField val uri: Uri?,
        private val descriptor: ParcelFileDescriptor?
    ) {
        @JvmField val fd: Int = descriptor?.fd ?: -1

        internal fun closeDescriptor() {
            try {
                descriptor?.close()
            } catch (ignored: Exception) {
            }
        }

        /** Size via {@code fstat(fd)}; never touches {@code /proc/self/fd/N} by path. */
        fun statSize(): Long {
            return descriptor?.statSize ?: -1L
        }

        /**
         * Returns an independent {@link InputStream} backed by {@code descriptor.dup()}.
         * Closing the returned stream closes only the duplicate fd, keeping this lease intact.
         */
        @Throws(IOException::class)
        fun openDupInputStream(): ParcelFileDescriptor.AutoCloseInputStream {
            if (descriptor == null) {
                throw IOException("Document descriptor is unavailable")
            }
            return ParcelFileDescriptor.AutoCloseInputStream(descriptor.dup())
        }
    }

    interface PermissionGrants {
        @Throws(IOException::class)
        fun take(uriString: String)
        fun release(uriString: String)
    }

    private val context: Context?
    private val prefs: SharedPreferences
    private val grants: PermissionGrants
    private val openDescriptors = LinkedHashMap<String, Opened>()
    private val stagedProjectors = LinkedHashMap<String, File>()

    constructor(context: Context) {
        val appContext = context.applicationContext
        this.context = appContext
        this.prefs = appContext.getSharedPreferences("external_models", Context.MODE_PRIVATE)
        this.grants = androidGrants(appContext)
    }

    /** Test seam that avoids Android framework APIs. */
    constructor(prefs: SharedPreferences) : this(prefs, noOpGrants())

    constructor(prefs: SharedPreferences, grants: PermissionGrants?) {
        this.context = null
        this.prefs = prefs
        this.grants = grants ?: noOpGrants()
    }

    @Synchronized
    fun list(): List<Entry> {
        val entries = ArrayList<Entry>()
        try {
            val array = JSONArray(prefs.getString("entries", "[]"))
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                entries.add(
                    Entry(
                        item.getString("uri"), item.optString("name", "GGUF"),
                        item.optBoolean("projector", false)
                    )
                )
            }
        } catch (ignored: Exception) {
            return Collections.emptyList()
        }
        return Collections.unmodifiableList(entries)
    }

    @Synchronized
    @Throws(IOException::class)
    fun remember(uri: Uri?, displayName: String?, projector: Boolean) {
        remember(uri?.toString(), displayName, projector, Collections.emptySet())
    }

    @Synchronized
    @Throws(IOException::class)
    fun remember(
        uri: Uri?, displayName: String?, projector: Boolean,
        protectedUris: Set<String>?
    ) {
        remember(uri?.toString(), displayName, projector, protectedUris)
    }

    @Synchronized
    @Throws(IOException::class)
    fun remember(
        uriString: String?, displayName: String?, projector: Boolean,
        protectedUris: Set<String>?
    ) {
        if (uriString == null || uriString.isEmpty()) throw IOException("Missing document URI")
        grants.take(uriString)
        val name = if (displayName == null || displayName.trim { it <= ' ' }.isEmpty()) {
            "GGUF"
        } else {
            displayName.trim { it <= ' ' }
        }
        val previous = list()
        val next = ArrayList<Entry>()
        for (entry in previous) {
            if (entry.uri != uriString) next.add(entry)
        }
        next.add(0, Entry(uriString, name, projector))
        while (next.size > 16) {
            var evictIndex = -1
            for (i in next.size - 1 downTo 1) {
                if (protectedUris == null || !protectedUris.contains(next[i].uri)) {
                    evictIndex = i
                    break
                }
            }
            if (evictIndex < 0) break
            next.removeAt(evictIndex)
        }
        save(next)
        revokeEvicted(previous, next, protectedUris)
    }

    /** Removes a URI from remembered external entries, closes any open descriptor, and releases permission. */
    @Synchronized
    fun forget(uriString: String?) {
        if (uriString == null || uriString.isEmpty()) return
        release(uriString)
        val previous = list()
        val next = ArrayList<Entry>()
        var changed = false
        for (entry in previous) {
            if (entry.uri == uriString) {
                changed = true
            } else {
                next.add(entry)
            }
        }
        if (changed) save(next)
        releasePersistablePermission(uriString)
    }

    private fun revokeEvicted(previous: List<Entry>, next: List<Entry>, protectedUris: Set<String>?) {
        val kept = HashSet<String>()
        for (entry in next) kept.add(entry.uri)
        for (entry in previous) {
            if (kept.contains(entry.uri)) continue
            if (protectedUris != null && protectedUris.contains(entry.uri)) continue
            releasePersistablePermission(entry.uri)
        }
    }

    private fun releasePersistablePermission(uriString: String?) {
        if (uriString == null || uriString.isEmpty()) return
        grants.release(uriString)
    }

    @Synchronized
    @Throws(IOException::class)
    fun open(uri: Uri?): Opened {
        if (uri == null) throw IOException("Missing document URI")
        val ctx = context ?: throw IOException("Android content resolver is unavailable")
        val descriptor = ctx.contentResolver.openFileDescriptor(uri, "r")
        if (descriptor == null || descriptor.fd < 0
            || descriptor.fileDescriptor == null || !descriptor.fileDescriptor.valid()
        ) {
            if (descriptor != null) {
                try {
                    descriptor.close()
                } catch (ignored: Exception) {
                }
            }
            throw IOException("Could not open the selected document")
        }
        val path = "/proc/self/fd/" + descriptor.fd
        val name = displayName(uri)
        val opened = Opened(path, name, uri, descriptor)
        val previous = openDescriptors.put(uri.toString(), opened)
        previous?.closeDescriptor()
        val oldStaged = stagedProjectors.remove(uri.toString())
        oldStaged?.delete()
        return opened
    }

    @Synchronized
    fun openedForPath(fdPath: String?): Opened? {
        if (fdPath == null || fdPath.isEmpty()) return null
        for (opened in openDescriptors.values) {
            if (fdPath == opened.path) return opened
        }
        return null
    }

    /**
     * Resolves a readable path for native APIs that still accept only a filesystem path (such as
     * {@code mtmd_init_from_file}). Uses {@code /proc/self/fd/N} directly with zero disk copy when
     * reopenable, otherwise streams via {@code descriptor.dup()} into a private cache staging file.
     */
    @Throws(IOException::class)
    fun resolveReadablePathForNativePathApi(opened: Opened?): String {
        if (opened == null) return ""
        if (canReopenPathReadOnly(opened.path)) {
            return opened.path
        }
        val ctx = context ?: throw IOException("Android content resolver is unavailable")
        val stageDir = File(ctx.cacheDir, "mmproj-stage")
        val activeStagedPaths = HashSet<String>()
        synchronized(this) {
            for (f in stagedProjectors.values) {
                activeStagedPaths.add(f.absolutePath)
            }
        }
        if (stageDir.isDirectory) {
            val existing = stageDir.listFiles()
            if (existing != null) {
                for (candidate in existing) {
                    if (candidate != null && candidate.name.startsWith("mmproj-")
                        && !activeStagedPaths.contains(candidate.absolutePath)
                    ) {
                        candidate.delete()
                    }
                }
            }
        }
        val staged = opened.openDupInputStream().use { input ->
            stageStreamToCache(input, stageDir)
        }
        synchronized(this) {
            val key = opened.uri?.toString() ?: ""
            val current = openDescriptors[key]
            if (current !== opened) {
                staged.delete()
                throw IOException("External projector was released")
            }
            val previousStaged = stagedProjectors.put(key, staged)
            if (previousStaged != null && previousStaged != staged) {
                previousStaged.delete()
            }
            return staged.absolutePath
        }
    }

    @Synchronized
    fun deleteStagedProjector(uri: String?) {
        if (uri == null || uri.isEmpty()) return
        val staged = stagedProjectors.remove(uri)
        staged?.delete()
    }

    @Synchronized
    fun release(uri: String?) {
        if (uri == null) return
        val opened = openDescriptors.remove(uri)
        opened?.closeDescriptor()
        val staged = stagedProjectors.remove(uri)
        staged?.delete()
    }

    /** Releases every open descriptor whose URI is not in {@code keepUris}. */
    @Synchronized
    fun releaseExcept(keepUris: Set<String>?) {
        val keep: Set<String> = keepUris ?: Collections.emptySet()
        val it = openDescriptors.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (keep.contains(entry.key)) continue
            it.remove()
            entry.value.closeDescriptor()
        }
        val stagedIt = stagedProjectors.entries.iterator()
        while (stagedIt.hasNext()) {
            val entry = stagedIt.next()
            if (keep.contains(entry.key)) continue
            stagedIt.remove()
            entry.value.delete()
        }
    }

    @Synchronized
    fun releaseAll() {
        for (opened in openDescriptors.values) {
            opened.closeDescriptor()
        }
        openDescriptors.clear()
        for (staged in stagedProjectors.values) {
            staged.delete()
        }
        stagedProjectors.clear()
    }

    private fun save(entries: List<Entry>) {
        prefs.edit().putString("entries", serialize(entries)).apply()
    }

    private fun displayName(uri: Uri): String {
        val ctx = context ?: return "GGUF"
        try {
            ctx.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
            }
        } catch (ignored: Exception) {
        }
        val last = uri.lastPathSegment
        return if (last.isNullOrEmpty()) "GGUF" else last
    }

    companion object {
        private fun noOpGrants(): PermissionGrants {
            return object : PermissionGrants {
                override fun take(uriString: String) {}
                override fun release(uriString: String) {}
            }
        }

        private fun androidGrants(context: Context): PermissionGrants {
            return object : PermissionGrants {
                @Throws(IOException::class)
                override fun take(uriString: String) {
                    try {
                        context.contentResolver.takePersistableUriPermission(
                            Uri.parse(uriString),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (e: SecurityException) {
                        throw IOException("Could not retain access to the selected document", e)
                    }
                }

                override fun release(uriString: String) {
                    try {
                        context.contentResolver.releasePersistableUriPermission(
                            Uri.parse(uriString),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (ignored: Exception) {
                        // Providers may not support persistable permissions or the grant may already be gone.
                    }
                }
            }
        }

        /** Returns {@code true} if {@code path} (e.g. {@code /proc/self/fd/N}) can be reopened by path. */
        @JvmStatic
        fun canReopenPathReadOnly(path: String?): Boolean {
            if (path == null || path.isEmpty()) return false
            return try {
                FileInputStream(path).use {
                    true
                }
            } catch (ignored: IOException) {
                false
            } catch (ignored: SecurityException) {
                false
            }
        }

        /** Streams {@code in} into a temp GGUF file in {@code stageDir}, deleting on any failure. */
        @JvmStatic
        @Throws(IOException::class)
        fun stageStreamToCache(`in`: InputStream?, stageDir: File?): File {
            val input = `in` ?: throw IOException("Missing input stream")
            val dir = stageDir ?: throw IOException("Missing staging directory")
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw IOException("Cannot create projector staging directory")
            }
            val temp = File.createTempFile("mmproj-", ".gguf", dir)
            var ok = false
            try {
                FileOutputStream(temp).use { out ->
                    val buffer = ByteArray(128 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                    ok = true
                }
                return temp
            } finally {
                if (!ok) {
                    temp.delete()
                }
            }
        }

        /** Pure JSON helper used by unit tests. */
        @JvmStatic
        fun serialize(entries: List<Entry>): String {
            val array = JSONArray()
            for (entry in entries) {
                val item = JSONObject()
                try {
                    item.put("uri", entry.uri)
                    item.put("name", entry.displayName)
                    item.put("projector", entry.projector)
                } catch (ignored: Exception) {
                }
                array.put(item)
            }
            return array.toString()
        }

        @JvmStatic
        fun deserialize(json: String?): List<Entry> {
            val entries = ArrayList<Entry>()
            if (json == null || json.trim { it <= ' ' }.isEmpty()) return entries
            try {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    entries.add(
                        Entry(
                            item.getString("uri"), item.optString("name", "GGUF"),
                            item.optBoolean("projector", false)
                        )
                    )
                }
            } catch (ignored: Exception) {
                return Collections.emptyList()
            }
            return entries
        }
    }
}
