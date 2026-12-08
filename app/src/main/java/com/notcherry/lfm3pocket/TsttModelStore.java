package com.notcherry.lfm3pocket;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** On-disk location for the optional in-app downloaded tstt model (not shipped in APK). */
public final class TsttModelStore {
    private static final String TAG = "TsttModelStore";

    private final Context appContext;
    private final File dir;
    private final File marker;
    private final File revisionFile;

    public TsttModelStore(Context context) {
        this(context.getApplicationContext(), new File(context.getFilesDir(), "tstt"));
    }

    TsttModelStore(Context appContext, File dir) {
        this.appContext = appContext;
        this.dir = dir;
        this.marker = new File(dir, ".tstt-download-complete");
        this.revisionFile = new File(dir, ".tstt-download-revision");
    }

    /** Package-visible for JVM contract tests (no Android Context). */
    TsttModelStore(File dir) {
        this(null, dir);
    }

    File directory() { return dir; }

    public File modelFile(TsttModelManifest.Variant variant) {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        return new File(dir, v.fileName);
    }

    File partialFile(TsttModelManifest.Variant variant) {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        return new File(dir, v.fileName + ".partial");
    }

    /** Removes only a failed in-flight download, preserving any verified model on disk. */
    void discardPartial(TsttModelManifest.Variant variant) {
        deleteFile(partialFile(variant));
    }

    /** Records the verified in-app model path and variant for speech STT (application context). */
    void persistDownloadedModelSelection(TsttModelManifest.Variant variant) {
        if (appContext == null) return;
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        RuntimePreferences prefs = new RuntimePreferences(appContext);
        prefs.setTsttModelVariant(v);
        prefs.setTsttModelPath(modelFile(v).getAbsolutePath());
    }

    public boolean isReady(TsttModelManifest.Variant variant) {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        File file = modelFile(v);
        return marker.isFile()
                && v.revisionPin().equals(storedRevision())
                && file.isFile()
                && file.length() > 1_000_000L;
    }

    public File readyModelFile() {
        for (TsttModelManifest.Variant v : TsttModelManifest.Variant.values()) {
            if (isReady(v)) return modelFile(v);
        }
        return null;
    }

    public boolean isAnyReady() {
        return readyModelFile() != null;
    }

    public String storedRevision() {
        if (!revisionFile.isFile()) return "";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(revisionFile), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception failed) {
            return "";
        }
    }

    public void markComplete(TsttModelManifest.Variant variant) throws IOException {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        dir.mkdirs();
        // Remove the other managed variant file so we do not leak 116 MB on disk when switching.
        for (TsttModelManifest.Variant other : TsttModelManifest.Variant.values()) {
            if (other != v) deleteFile(modelFile(other));
        }
        try (FileOutputStream revision = new FileOutputStream(revisionFile)) {
            revision.write(v.revisionPin().getBytes(StandardCharsets.UTF_8));
            revision.flush();
        }
        if (!marker.exists() && !marker.createNewFile()) {
            throw new IOException("Could not create tstt download marker");
        }
    }

    /** Deletes the managed in-app download artifacts without touching other user-provided files. */
    public void clear() {
        deleteFile(marker);
        deleteFile(revisionFile);
        for (TsttModelManifest.Variant v : TsttModelManifest.Variant.values()) {
            deleteFile(modelFile(v));
            deleteFile(partialFile(v));
        }
    }

    private static void deleteFile(File file) {
        if (file == null || !file.exists() || file.isDirectory()) return;
        if (!file.delete()) Log.w(TAG, "Could not delete " + file.getAbsolutePath());
    }
}
