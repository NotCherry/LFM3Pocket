package com.notcherry.lfm3pocket;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JNI bridge to the spelabs-ai/tstt C99 speech-to-text runtime.
 * Models are memory-mapped directly from disk via {@code tstt_load(path)}.
 */
public final class TsttBridge {
    private static final Object LOCK = new Object();
    private static volatile boolean loadedAttempted;
    private static volatile boolean nativeAvailable;
    private static volatile String loadedModelPath = "";
    private static volatile boolean modelLoaded;

    /** Test-only seam for JVM and instrumentation tests when native tstt is stubbed. */
    interface TestHook {
        SttAvailability availability(String modelPath);
        SttResult transcribe(String modelPath, float[] pcm16kMono, AtomicBoolean cancelled);
    }

    static volatile TestHook testHook;

    private TsttBridge() {}

    public static boolean isNativeAvailable() {
        TestHook hook = testHook;
        if (hook != null) return true;
        ensureLoaded();
        return nativeAvailable;
    }

    /** Unmaps and clears cached loaded-model state when the user removes or replaces the .tstt file. */
    public static synchronized void resetLoadedModel() {
        synchronized (LOCK) {
            modelLoaded = false;
            loadedModelPath = "";
            if (nativeAvailable) {
                try {
                    nativeUnload();
                } catch (Throwable ignored) {
                    // Best-effort unmap.
                }
            }
        }
    }

    public static synchronized SttAvailability availability(String modelPath) {
        TestHook hook = testHook;
        if (hook != null) return hook.availability(modelPath);
        ensureLoaded();
        if (!nativeAvailable) {
            return SttAvailability.unavailable("tstt runtime is not available in this build");
        }
        File model = modelPath == null ? null : new File(modelPath.trim());
        if (model == null || modelPath.trim().isEmpty()) {
            return SttAvailability.unavailable("Select or download a tstt model (.tstt)");
        }
        if (!model.isFile() || model.length() <= 0L) {
            return SttAvailability.unavailable("tstt model is missing or unreadable");
        }
        return SttAvailability.ready();
    }

    public static synchronized SttResult transcribe(String modelPath, float[] pcm16kMono, AtomicBoolean cancelled) {
        TestHook hook = testHook;
        if (hook != null) return hook.transcribe(modelPath, pcm16kMono, cancelled);
        ensureLoaded();
        if (!nativeAvailable) {
            return SttResult.unavailable("tstt runtime is not available in this build");
        }
        if (cancelled != null && cancelled.get()) return SttResult.cancelled();
        SttAvailability avail = availability(modelPath);
        if (!avail.available) return SttResult.unavailable(avail.message);
        if (pcm16kMono == null || pcm16kMono.length == 0) {
            return SttResult.empty("No audio captured");
        }
        synchronized (LOCK) {
            if (cancelled != null && cancelled.get()) return SttResult.cancelled();
            String path = modelPath.trim();
            if (!modelLoaded || !path.equals(loadedModelPath)) {
                String loadError = loadModel(path);
                if (loadError != null) {
                    modelLoaded = false;
                    loadedModelPath = "";
                    return SttResult.error(loadError);
                }
                modelLoaded = true;
                loadedModelPath = path;
            }
            if (cancelled != null && cancelled.get()) return SttResult.cancelled();
            String text = nativeTranscribe(pcm16kMono, pcm16kMono.length);
            if (cancelled != null && cancelled.get()) return SttResult.cancelled();
            if (text == null) {
                String err = nativeLastError();
                if (err == null || err.trim().isEmpty()) err = "tstt transcription failed";
                return SttResult.error(err);
            }
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                return SttResult.empty("No speech detected");
            }
            return SttResult.ok(trimmed);
        }
    }

    private static String loadModel(String path) {
        try {
            int threads = 1;
            try {
                threads = Math.max(1, CpuTopology.recommendedDecodeThreads());
            } catch (Throwable ignored) {
                // Keep single-thread default if topology probe is unavailable.
            }
            int rc = nativeLoad(path, threads);
            if (rc < 0) {
                String err = nativeLastError();
                return err == null || err.trim().isEmpty() ? "Could not load tstt model" : err;
            }
            return null;
        } catch (UnsatisfiedLinkError e) {
            nativeAvailable = false;
            return "tstt runtime is not available in this build";
        } catch (Throwable t) {
            return "Could not load tstt model: " + t.getMessage();
        }
    }

    private static void ensureLoaded() {
        if (loadedAttempted) return;
        synchronized (TsttBridge.class) {
            if (loadedAttempted) return;
            loadedAttempted = true;
            try {
                System.loadLibrary("lfm3pocket");
                nativeAvailable = nativeProbe();
            } catch (Throwable ignored) {
                nativeAvailable = false;
            }
        }
    }

    private static native boolean nativeProbe();
    private static native int nativeLoad(String modelPath, int threads);
    private static native void nativeUnload();
    private static native String nativeLastError();
    private static native String nativeTranscribe(float[] pcm, int samples);
}
