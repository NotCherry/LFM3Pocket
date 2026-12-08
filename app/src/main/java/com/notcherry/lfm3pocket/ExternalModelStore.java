package com.notcherry.lfm3pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Remembers SAF document URIs for GGUF files and opens them as readable file
 * descriptors so llama.cpp can mmap directly via {@code dup(fd)} / {@code fdopen}
 * without copying into private storage or reopening {@code /proc/self/fd/N}.
 */
public final class ExternalModelStore {
    public static final class Entry {
        public final String uri;
        public final String displayName;
        public final boolean projector;

        public Entry(String uri, String displayName, boolean projector) {
            this.uri = uri;
            this.displayName = displayName;
            this.projector = projector;
        }
    }

    public static final class Opened {
        public final String path;
        public final String displayName;
        public final Uri uri;
        public final int fd;
        private final ParcelFileDescriptor descriptor;

        Opened(String path, String displayName, Uri uri, ParcelFileDescriptor descriptor) {
            this.path = path;
            this.displayName = displayName;
            this.uri = uri;
            this.descriptor = descriptor;
            this.fd = descriptor == null ? -1 : descriptor.getFd();
        }

        /** Size via {@code fstat(fd)}; never touches {@code /proc/self/fd/N} by path. */
        public long statSize() {
            return descriptor == null ? -1L : descriptor.getStatSize();
        }

        /**
         * Returns an independent {@link InputStream} backed by {@code descriptor.dup()}.
         * Closing the returned stream closes only the duplicate fd, keeping this lease intact.
         */
        public ParcelFileDescriptor.AutoCloseInputStream openDupInputStream() throws IOException {
            if (descriptor == null) {
                throw new IOException("Document descriptor is unavailable");
            }
            return new ParcelFileDescriptor.AutoCloseInputStream(descriptor.dup());
        }
    }

    interface PermissionGrants {
        void take(String uriString) throws IOException;
        void release(String uriString);
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final PermissionGrants grants;
    private final Map<String, Opened> openDescriptors = new LinkedHashMap<>();
    private final Map<String, File> stagedProjectors = new LinkedHashMap<>();

    public ExternalModelStore(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("external_models", Context.MODE_PRIVATE);
        this.grants = androidGrants(this.context);
    }

    /** Test seam that avoids Android framework APIs. */
    ExternalModelStore(SharedPreferences prefs) {
        this(prefs, noOpGrants());
    }

    ExternalModelStore(SharedPreferences prefs, PermissionGrants grants) {
        this.context = null;
        this.prefs = prefs;
        this.grants = grants == null ? noOpGrants() : grants;
    }

    private static PermissionGrants noOpGrants() {
        return new PermissionGrants() {
            @Override public void take(String uriString) { }
            @Override public void release(String uriString) { }
        };
    }

    private static PermissionGrants androidGrants(final Context context) {
        return new PermissionGrants() {
            @Override public void take(String uriString) throws IOException {
                try {
                    context.getContentResolver().takePersistableUriPermission(Uri.parse(uriString),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException e) {
                    throw new IOException("Could not retain access to the selected document", e);
                }
            }

            @Override public void release(String uriString) {
                try {
                    context.getContentResolver().releasePersistableUriPermission(Uri.parse(uriString),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                    // Providers may not support persistable permissions or the grant may already be gone.
                }
            }
        };
    }

    public synchronized List<Entry> list() {
        ArrayList<Entry> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString("entries", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                entries.add(new Entry(item.getString("uri"), item.optString("name", "GGUF"),
                        item.optBoolean("projector", false)));
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(entries);
    }

    public synchronized void remember(Uri uri, String displayName, boolean projector) throws IOException {
        remember(uri == null ? null : uri.toString(), displayName, projector, java.util.Collections.emptySet());
    }

    public synchronized void remember(Uri uri, String displayName, boolean projector,
                                      java.util.Set<String> protectedUris) throws IOException {
        remember(uri == null ? null : uri.toString(), displayName, projector, protectedUris);
    }

    synchronized void remember(String uriString, String displayName, boolean projector,
                               java.util.Set<String> protectedUris) throws IOException {
        if (uriString == null || uriString.isEmpty()) throw new IOException("Missing document URI");
        grants.take(uriString);
        String name = displayName == null || displayName.trim().isEmpty() ? "GGUF" : displayName.trim();
        List<Entry> previous = list();
        ArrayList<Entry> next = new ArrayList<>();
        for (Entry entry : previous) {
            if (!entry.uri.equals(uriString)) next.add(entry);
        }
        next.add(0, new Entry(uriString, name, projector));
        while (next.size() > 16) {
            int evictIndex = -1;
            for (int i = next.size() - 1; i >= 1; i--) {
                if (protectedUris == null || !protectedUris.contains(next.get(i).uri)) {
                    evictIndex = i;
                    break;
                }
            }
            if (evictIndex < 0) break;
            next.remove(evictIndex);
        }
        save(next);
        revokeEvicted(previous, next, protectedUris);
    }

    /** Removes a URI from remembered external entries, closes any open descriptor, and releases permission. */
    public synchronized void forget(String uriString) {
        if (uriString == null || uriString.isEmpty()) return;
        release(uriString);
        List<Entry> previous = list();
        ArrayList<Entry> next = new ArrayList<>();
        boolean changed = false;
        for (Entry entry : previous) {
            if (entry.uri.equals(uriString)) {
                changed = true;
            } else {
                next.add(entry);
            }
        }
        if (changed) save(next);
        releasePersistablePermission(uriString);
    }

    private void revokeEvicted(List<Entry> previous, List<Entry> next, java.util.Set<String> protectedUris) {
        java.util.HashSet<String> kept = new java.util.HashSet<>();
        for (Entry entry : next) kept.add(entry.uri);
        for (Entry entry : previous) {
            if (kept.contains(entry.uri)) continue;
            if (protectedUris != null && protectedUris.contains(entry.uri)) continue;
            releasePersistablePermission(entry.uri);
        }
    }

    private void releasePersistablePermission(String uriString) {
        if (uriString == null || uriString.isEmpty()) return;
        grants.release(uriString);
    }

    public synchronized Opened open(Uri uri) throws IOException {
        if (uri == null) throw new IOException("Missing document URI");
        if (context == null) throw new IOException("Android content resolver is unavailable");
        ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
        if (descriptor == null || descriptor.getFd() < 0
                || descriptor.getFileDescriptor() == null || !descriptor.getFileDescriptor().valid()) {
            if (descriptor != null) {
                try { descriptor.close(); } catch (Exception ignored) { }
            }
            throw new IOException("Could not open the selected document");
        }
        String path = "/proc/self/fd/" + descriptor.getFd();
        String name = displayName(uri);
        Opened opened = new Opened(path, name, uri, descriptor);
        Opened previous = openDescriptors.put(uri.toString(), opened);
        if (previous != null && previous.descriptor != null) {
            try { previous.descriptor.close(); } catch (Exception ignored) { }
        }
        File oldStaged = stagedProjectors.remove(uri.toString());
        if (oldStaged != null) {
            oldStaged.delete();
        }
        return opened;
    }

    public synchronized Opened openedForPath(String fdPath) {
        if (fdPath == null || fdPath.isEmpty()) return null;
        for (Opened opened : openDescriptors.values()) {
            if (fdPath.equals(opened.path)) return opened;
        }
        return null;
    }

    /** Returns {@code true} if {@code path} (e.g. {@code /proc/self/fd/N}) can be reopened by path. */
    static boolean canReopenPathReadOnly(String path) {
        if (path == null || path.isEmpty()) return false;
        try (FileInputStream ignored = new FileInputStream(path)) {
            return true;
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    /** Streams {@code in} into a temp GGUF file in {@code stageDir}, deleting on any failure. */
    static File stageStreamToCache(InputStream in, File stageDir) throws IOException {
        if (in == null) throw new IOException("Missing input stream");
        if (stageDir == null) throw new IOException("Missing staging directory");
        if (!stageDir.isDirectory() && !stageDir.mkdirs()) {
            throw new IOException("Cannot create projector staging directory");
        }
        File temp = File.createTempFile("mmproj-", ".gguf", stageDir);
        boolean ok = false;
        try (FileOutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
            ok = true;
            return temp;
        } finally {
            if (!ok) {
                temp.delete();
            }
        }
    }

    /**
     * Resolves a readable path for native APIs that still accept only a filesystem path (such as
     * {@code mtmd_init_from_file}). Uses {@code /proc/self/fd/N} directly with zero disk copy when
     * reopenable, otherwise streams via {@code descriptor.dup()} into a private cache staging file.
     */
    public String resolveReadablePathForNativePathApi(Opened opened) throws IOException {
        if (opened == null) return "";
        if (canReopenPathReadOnly(opened.path)) {
            return opened.path;
        }
        if (context == null) throw new IOException("Android content resolver is unavailable");
        File stageDir = new File(context.getCacheDir(), "mmproj-stage");
        HashSet<String> activeStagedPaths = new HashSet<>();
        synchronized (this) {
            for (File f : stagedProjectors.values()) {
                if (f != null) activeStagedPaths.add(f.getAbsolutePath());
            }
        }
        if (stageDir.isDirectory()) {
            File[] existing = stageDir.listFiles();
            if (existing != null) {
                for (File candidate : existing) {
                    if (candidate != null && candidate.getName().startsWith("mmproj-")
                            && !activeStagedPaths.contains(candidate.getAbsolutePath())) {
                        candidate.delete();
                    }
                }
            }
        }
        File staged;
        try (ParcelFileDescriptor.AutoCloseInputStream in = opened.openDupInputStream()) {
            staged = stageStreamToCache(in, stageDir);
        }
        synchronized (this) {
            String key = opened.uri == null ? "" : opened.uri.toString();
            Opened current = openDescriptors.get(key);
            if (current != opened) {
                staged.delete();
                throw new IOException("External projector was released");
            }
            File previousStaged = stagedProjectors.put(key, staged);
            if (previousStaged != null && !previousStaged.equals(staged)) {
                previousStaged.delete();
            }
            return staged.getAbsolutePath();
        }
    }

    public synchronized void deleteStagedProjector(String uri) {
        if (uri == null || uri.isEmpty()) return;
        File staged = stagedProjectors.remove(uri);
        if (staged != null) {
            staged.delete();
        }
    }

    public synchronized void release(String uri) {
        if (uri == null) return;
        Opened opened = openDescriptors.remove(uri);
        if (opened != null && opened.descriptor != null) {
            try { opened.descriptor.close(); } catch (Exception ignored) { }
        }
        File staged = stagedProjectors.remove(uri);
        if (staged != null) {
            staged.delete();
        }
    }

    /** Releases every open descriptor whose URI is not in {@code keepUris}. */
    public synchronized void releaseExcept(java.util.Set<String> keepUris) {
        Set<String> keep = keepUris == null ? Collections.emptySet() : keepUris;
        Iterator<Map.Entry<String, Opened>> it = openDescriptors.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Opened> entry = it.next();
            if (keep.contains(entry.getKey())) continue;
            it.remove();
            if (entry.getValue() != null && entry.getValue().descriptor != null) {
                try { entry.getValue().descriptor.close(); } catch (Exception ignored) { }
            }
        }
        Iterator<Map.Entry<String, File>> stagedIt = stagedProjectors.entrySet().iterator();
        while (stagedIt.hasNext()) {
            Map.Entry<String, File> entry = stagedIt.next();
            if (keep.contains(entry.getKey())) continue;
            stagedIt.remove();
            if (entry.getValue() != null) {
                entry.getValue().delete();
            }
        }
    }

    public synchronized void releaseAll() {
        for (Opened opened : openDescriptors.values()) {
            if (opened != null && opened.descriptor != null) {
                try { opened.descriptor.close(); } catch (Exception ignored) { }
            }
        }
        openDescriptors.clear();
        for (File staged : stagedProjectors.values()) {
            if (staged != null) {
                staged.delete();
            }
        }
        stagedProjectors.clear();
    }

    /** Pure JSON helper used by unit tests. */
    public static String serialize(List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) {
            JSONObject item = new JSONObject();
            try {
                item.put("uri", entry.uri);
                item.put("name", entry.displayName);
                item.put("projector", entry.projector);
            } catch (Exception ignored) { }
            array.put(item);
        }
        return array.toString();
    }

    public static List<Entry> deserialize(String json) {
        ArrayList<Entry> entries = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return entries;
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                entries.add(new Entry(item.getString("uri"), item.optString("name", "GGUF"),
                        item.optBoolean("projector", false)));
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return entries;
    }

    private void save(List<Entry> entries) {
        prefs.edit().putString("entries", serialize(entries)).apply();
    }

    private String displayName(Uri uri) {
        if (context == null) return "GGUF";
        try (android.database.Cursor cursor = context.getContentResolver().query(uri,
                new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (Exception ignored) { }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "GGUF" : last;
    }
}
