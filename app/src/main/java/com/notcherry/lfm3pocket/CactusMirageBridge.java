package com.notcherry.lfm3pocket;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * JNI bridge to the upstream Cactus runtime (Mirage vision). The native library
 * is optional: when the Cactus runtime artifacts are not linked/available, calls
 * report unavailable.
 */
public final class CactusMirageBridge {
    private static final int CACTUS_VISION = 4;
    private static final Object LOCK = CactusRuntimeLock.LOCK;
    private static volatile boolean loadedAttempted;
    private static volatile boolean nativeAvailable;
    private static volatile String loadedModelPath = "";
    private static volatile boolean modelLoaded;
    private static volatile long loadedGeneration = -1L;

    /** Test-only seam for JVM and instrumentation tests when native Cactus is stubbed. */
    interface TestHook {
        MirageAvailability availability(String modelPath);

        MirageDescribeResult describe(
                String modelPath,
                ByteBuffer rgb,
                int width,
                int height,
                String optionsJson,
                String language,
                String keywords);
    }

    static volatile TestHook testHook;

    private CactusMirageBridge() {}

    public static boolean isNativeAvailable() {
        TestHook hook = testHook;
        if (hook != null) return true;
        ensureLoaded();
        return nativeAvailable;
    }

    /** Clears cached loaded-model state when the user removes or replaces the Mirage file. */
    public static void resetLoadedModel() {
        synchronized (LOCK) {
            modelLoaded = false;
            loadedModelPath = "";
            loadedGeneration = -1L;
        }
    }

    /** Mirrors native DOTPROD guard (docs/adr/0001-arm64-dotprod-and-kv-residency.md). */
    static boolean cactusCpuSupported() {
        for (String abi : android.os.Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equalsIgnoreCase(abi)) {
                return CpuTopology.hasDotProd();
            }
        }
        return true;
    }

    public static synchronized MirageAvailability availability(String modelPath) {
        TestHook hook = testHook;
        if (hook != null) return hook.availability(modelPath);
        ensureLoaded();
        if (!nativeAvailable) {
            return MirageAvailability.unavailable("Mirage runtime is not available in this build");
        }
        String problem = modelPathProblem(modelPath);
        if (problem != null) return MirageAvailability.unavailable(problem);
        return MirageAvailability.ready();
    }

    public static MirageDescribeResult describe(
            String modelPath,
            byte[] packedRgb,
            int width,
            int height,
            String optionsJson,
            String language,
            String keywords) {
        if (packedRgb == null) {
            return new MirageDescribeResult.Error("RGB pixel bytes are required");
        }
        return describe(
                modelPath,
                ByteBuffer.wrap(packedRgb),
                width,
                height,
                optionsJson,
                language,
                keywords);
    }

    public static MirageDescribeResult describe(
            String modelPath,
            ByteBuffer packedRgb,
            int width,
            int height,
            String optionsJson,
            String language,
            String keywords) {
        TestHook hook = testHook;
        if (hook != null) {
            return hook.describe(
                    modelPath, packedRgb, width, height, optionsJson, language, keywords);
        }
        ensureLoaded();
        if (!nativeAvailable) {
            return new MirageDescribeResult.Unavailable(
                    "Mirage runtime is not available in this build");
        }
        String modelProblem = modelPathProblem(modelPath);
        if (modelProblem != null) return new MirageDescribeResult.Error(modelProblem);
        ByteBuffer directRgb = prepareRgb(packedRgb, width, height);
        if (directRgb == null) {
            return new MirageDescribeResult.Error(
                    "invalid image: rgb must hold width x height x 3 bytes");
        }
        String options = optionsJson == null || optionsJson.trim().isEmpty() ? "{}" : optionsJson;
        String lang = language == null ? "" : language;
        String keys = keywords == null ? "" : keywords;
        synchronized (LOCK) {
            String path = modelPath.trim();
            if (!modelLoaded
                    || !path.equals(loadedModelPath)
                    || loadedGeneration != CactusRuntimeLock.currentGeneration()) {
                String loadError = loadModel(path);
                // Any load attempt may have replaced the resident Cactus model;
                // invalidate the sibling bridge cache either way.
                long generation = CactusRuntimeLock.markLoaded();
                if (loadError != null) {
                    modelLoaded = false;
                    loadedModelPath = "";
                    loadedGeneration = -1L;
                    return new MirageDescribeResult.Error(loadError);
                }
                modelLoaded = true;
                loadedModelPath = path;
                loadedGeneration = generation;
            }
            String raw = nativeDescribe(
                    directRgb,
                    width,
                    height,
                    options,
                    lang,
                    keys,
                    CpuTopology.recommendedDecodeThreads());
            if (raw == null) {
                String err = nativeLastError();
                if (err == null || err.trim().isEmpty()) err = "Cactus Mirage describe failed";
                return new MirageDescribeResult.Error(err);
            }
            MirageRecordParseResult parsed = MirageRecord.parse(raw);
            if (parsed instanceof MirageRecordParseResult.Success) {
                return new MirageDescribeResult.Success(
                        ((MirageRecordParseResult.Success) parsed).getRecord());
            }
            MirageRecordParseResult.Error parseError = (MirageRecordParseResult.Error) parsed;
            return new MirageDescribeResult.Error(
                    "Malformed Mirage record: " + parseError.getMessage());
        }
    }

    private static String modelPathProblem(String modelPath) {
        if (modelPath == null || modelPath.trim().isEmpty()) {
            return "Select a Cactus Mirage model (.cact)";
        }
        File model = new File(modelPath.trim());
        if (!model.isFile() || model.length() <= 0L) {
            return "Cactus Mirage model is missing or unreadable";
        }
        return null;
    }

    private static ByteBuffer prepareRgb(ByteBuffer rgb, int width, int height) {
        if (rgb == null || width <= 0 || height <= 0) return null;
        long expected = (long) width * (long) height * 3L;
        if (expected <= 0L || expected > Integer.MAX_VALUE) return null;
        if (rgb.remaining() != (int) expected) return null;
        ByteBuffer slice = rgb.duplicate().slice();
        slice.limit((int) expected);
        if (slice.isDirect() && !slice.isReadOnly()) return slice;
        ByteBuffer copy = ByteBuffer.allocateDirect((int) expected);
        copy.put(slice);
        copy.flip();
        return copy;
    }

    private static String loadModel(String path) {
        try {
            byte[] bytes = readAll(new File(path));
            if (bytes.length == 0) return "Cactus Mirage model is empty";
            int rc = nativeLoad(bytes);
            if (rc < 0) {
                String err = nativeLastError();
                return err == null || err.trim().isEmpty()
                        ? "Could not load Cactus Mirage model"
                        : err;
            }
            int models = nativeModels();
            if (models < 0 || (models & CACTUS_VISION) == 0) {
                return "Selected file is not a Cactus Mirage vision model";
            }
            try {
                nativeSetThreads(CpuTopology.recommendedDecodeThreads());
            } catch (Throwable ignored) {
                // Keep runtime defaults if thread tuning is unavailable.
            }
            return null;
        } catch (IOException e) {
            return "Could not read Cactus Mirage model: " + e.getMessage();
        } catch (UnsatisfiedLinkError e) {
            nativeAvailable = false;
            return "Cactus runtime is not available in this build";
        } catch (Throwable t) {
            return "Could not load Cactus Mirage model: " + t.getMessage();
        }
    }

    private static void ensureLoaded() {
        if (loadedAttempted) return;
        synchronized (CactusMirageBridge.class) {
            if (loadedAttempted) return;
            loadedAttempted = true;
            try {
                // Load liblfm3pocket explicitly so availability() works before NativeBridge loads a GGUF.
                System.loadLibrary("lfm3pocket");
                // Implemented in liblfm3pocket when built with HANAMI_CACTUS_MIRAGE.
                nativeAvailable = nativeProbe() && cactusCpuSupported();
            } catch (Throwable ignored) {
                nativeAvailable = false;
            }
        }
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) Math.max(0, file.length())];
            int offset = 0;
            while (offset < data.length) {
                int read = in.read(data, offset, data.length - offset);
                if (read < 0) break;
                offset += read;
            }
            if (offset == data.length) return data;
            byte[] out = new byte[offset];
            System.arraycopy(data, 0, out, 0, offset);
            return out;
        }
    }

    private static native boolean nativeProbe();
    private static native int nativeLoad(byte[] modelBytes);
    private static native int nativeModels();
    private static native void nativeSetThreads(int threads);
    private static native String nativeLastError();
    private static native String nativeDescribe(
            ByteBuffer rgb,
            int width,
            int height,
            String optionsJson,
            String language,
            String keywords,
            int threads);
}
