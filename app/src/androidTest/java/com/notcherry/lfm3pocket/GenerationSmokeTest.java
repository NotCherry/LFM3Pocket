package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public final class GenerationSmokeTest {
    @Test public void nativeGenerationStreamsStopsAndCanRestart() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String modelPath = InstrumentationRegistry.getArguments().getString("modelPath");
        File modelFile = modelPath == null || modelPath.trim().isEmpty()
                ? copyPackagedSmokeModel(context)
                : new File(modelPath);
        assertTrue("Smoke GGUF must exist (run provision-smoke-model.sh before building androidTest)",
                modelFile.isFile());

        long handle = NativeBridge.loadModel(modelFile.getAbsolutePath(), null);
        assertTrue("Native engine failed to load smoke GGUF", handle != 0L);
        try {
            CountDownLatch firstToken = new CountDownLatch(1);
            CountDownLatch firstFinished = new CountDownLatch(1);
            StringBuilder streamed = new StringBuilder();
            AtomicReference<String> error = new AtomicReference<>();
            NativeBridge.resetStop();
            Thread generation = new Thread(() -> {
                try {
                    error.set(NativeBridge.generate(handle,
                            "Once upon a time, a small robot", null, 512, piece -> {
                                streamed.append(piece);
                                firstToken.countDown();
                            }));
                } catch (Throwable t) {
                    error.set(t.toString());
                } finally {
                    firstFinished.countDown();
                }
            }, "lfm3-smoke-generation");
            generation.start();

            assertTrue("No token streamed within 30 seconds", firstToken.await(30, TimeUnit.SECONDS));
            NativeBridge.stop();
            assertTrue("Stop did not finish generation", firstFinished.await(30, TimeUnit.SECONDS));
            assertTrue("Generation did not stream text", streamed.length() > 0);
            assertNull("Generation reported an error: " + error.get(), error.get());

            NativeBridge.resetStop();
            CountDownLatch retryFinished = new CountDownLatch(1);
            StringBuilder retry = new StringBuilder();
            AtomicReference<String> retryError = new AtomicReference<>();
            final int[] reportedThreads = new int[] { -1, -1 };
            final int[] reportedKvReuse = new int[] { -1, -1 };
            Thread secondGeneration = new Thread(() -> {
                try {
                    retryError.set(NativeBridge.generateWithSettings(handle,
                            "A short story:", null,
                            new InferenceSettings(512, 2, 12, false),
                            new NativeBridge.TokenSink() {
                                @Override public void onToken(String piece) {
                                    retry.append(piece);
                                }
                                @Override public void onProgress(String stage, int done, int total) {
                                    if ("threads".equals(stage)) {
                                        reportedThreads[0] = done;
                                        reportedThreads[1] = total;
                                    } else if ("kv_reuse".equals(stage)) {
                                        reportedKvReuse[0] = done;
                                        reportedKvReuse[1] = total;
                                    }
                                }
                            }));
                } catch (Throwable t) {
                    retryError.set(t.toString());
                } finally {
                    retryFinished.countDown();
                }
            }, "lfm3-smoke-retry");
            secondGeneration.start();
            assertTrue("Generation after Stop did not finish", retryFinished.await(30, TimeUnit.SECONDS));
            assertNull("Retry reported an error: " + retryError.get(), retryError.get());
            assertTrue("Generation after Stop produced no output: " + retryError.get(), retry.length() > 0);
            assertTrue("Native must report active decode/batch threads, got "
                            + reportedThreads[0] + "/" + reportedThreads[1],
                    reportedThreads[0] >= 1 && reportedThreads[1] >= reportedThreads[0]);
            assertTrue("Native must report kv_reuse prompt count, got "
                            + reportedKvReuse[0] + "/" + reportedKvReuse[1],
                    reportedKvReuse[0] >= 0 && reportedKvReuse[1] > 0);

            NativeBridge.resetStop();
            String bench = NativeBridge.runBenchmarkUtf8(handle, 16, 8, 512, 2);
            assertTrue("Benchmark must report batch_threads alongside decode threads: " + bench,
                    bench != null && bench.contains("batch_threads="));
            assertTrue("Benchmark must exercise speculative decode path: " + bench,
                    bench.contains("tg (speculative)") || bench.contains("spec accept:"));
        } finally {
            NativeBridge.stop();
            NativeBridge.unloadModel(handle);
        }
    }

    @Test public void nativeLazyToolGrammarStreamsWithoutHangingOrCrashing() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String modelPath = InstrumentationRegistry.getArguments().getString("modelPath");
        File modelFile = modelPath == null || modelPath.trim().isEmpty()
                ? copyPackagedSmokeModel(context)
                : new File(modelPath);
        assertTrue("Smoke GGUF must exist", modelFile.isFile());

        long handle = NativeBridge.loadModel(modelFile.getAbsolutePath(), null);
        assertTrue("Native engine failed to load smoke GGUF", handle != 0L);
        try {
            String grammar = LfmToolGrammar.build(
                    LfmToolCatalog.coreTools(LfmToolCatalog.Capabilities.offlineDefaults()));
            assertTrue("Core tool grammar must be non-empty", !grammar.isEmpty());

            CountDownLatch firstToken = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(1);
            StringBuilder streamed = new StringBuilder();
            AtomicReference<String> error = new AtomicReference<>();
            NativeBridge.resetModelStop(handle);
            InferenceSettings settings = new InferenceSettings(512, 2, 64, false);
            Thread gen = new Thread(() -> {
                try {
                    error.set(NativeBridge.generateWithMediaSettingsAndGrammar(
                            handle,
                            "Once upon a time, a curious little cat",
                            null,
                            settings,
                            grammar,
                            LfmToolGrammar.LAZY_TRIGGER_PATTERN,
                            piece -> {
                                streamed.append(piece);
                                firstToken.countDown();
                            }));
                } catch (Throwable t) {
                    error.set(t.toString());
                } finally {
                    done.countDown();
                }
            }, "lfm3-lazy-grammar-smoke");
            gen.start();

            assertTrue("No token streamed with lazy tool grammar within 30 seconds",
                    firstToken.await(30, TimeUnit.SECONDS));
            assertTrue("Lazy grammar generation did not finish within 45 seconds",
                    done.await(45, TimeUnit.SECONDS));
            assertNull("Lazy grammar generation reported an error: " + error.get(), error.get());
            assertTrue("Lazy grammar generation produced no tokens", streamed.length() > 0);
        } finally {
            NativeBridge.requestStop(handle);
            NativeBridge.unloadModel(handle);
        }
    }

    @Test public void nativeLoadsAndGeneratesFromUnreopenableFileDescriptor() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String modelPath = InstrumentationRegistry.getArguments().getString("modelPath");
        File modelFile = modelPath == null || modelPath.trim().isEmpty()
                ? copyPackagedSmokeModel(context)
                : new File(modelPath);
        assertTrue("Smoke GGUF must exist", modelFile.isFile());

        File restricted = new File(context.getCacheDir(), "smoke-restricted-" + System.nanoTime() + ".gguf");
        try (java.io.FileInputStream in = new java.io.FileInputStream(modelFile);
             FileOutputStream out = new FileOutputStream(restricted)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            out.getFD().sync();
        }

        android.os.ParcelFileDescriptor pfd = null;
        try {
            pfd = android.os.ParcelFileDescriptor.open(restricted, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
            android.system.Os.chmod(restricted.getAbsolutePath(), 0);
            String fdPath = "/proc/self/fd/" + pfd.getFd();

            // Negative control: reopening /proc/self/fd/N by path must fail with EACCES under chmod 0000.
            try (java.io.FileInputStream ignored = new java.io.FileInputStream(fdPath)) {
                org.junit.Assert.fail("Expected FileNotFoundException reopening chmod-0000 /proc/self/fd path");
            } catch (java.io.FileNotFoundException expected) {
                assertTrue(expected.getMessage() != null);
            }

            long handle = NativeBridge.loadModelWithBackendAndFd(
                    fdPath, pfd.getFd(), null, GpuBackend.OFF.nativeMode(), "");
            assertTrue("Native engine failed to load smoke GGUF via FD", handle != 0L);
            try {
                NativeBridge.resetModelStop(handle);
                StringBuilder out = new StringBuilder();
                String err = NativeBridge.generateWithSettings(
                        handle, "Once upon a time", null,
                        new InferenceSettings(512, 2, 8, false),
                        out::append);
                assertNull("Generation from FD reported an error: " + err, err);
                assertTrue("Generation from FD produced no tokens", out.length() > 0);
            } finally {
                NativeBridge.requestStop(handle);
                NativeBridge.unloadModel(handle);
            }

            // Also verify legacy loadModel(/proc/self/fd/N) auto-upgrades to dup(fd).
            long handleFromProcPath = NativeBridge.loadModel(fdPath, null);
            assertTrue("NativeBridge.loadModel(/proc/self/fd/N) should auto-upgrade to dup(fd)",
                    handleFromProcPath != 0L);
            NativeBridge.unloadModel(handleFromProcPath);
        } finally {
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) { }
            }
            try { android.system.Os.chmod(restricted.getAbsolutePath(), 0600); }
            catch (android.system.ErrnoException ignored) { }
            restricted.delete();
        }
    }

    /**
     * The fixture is packaged into the instrumentation APK by the host build.
     * The Android emulator never fetches GGUF weights over the network.
     */
    static File copyPackagedSmokeModel(Context context) throws Exception {
        File destination = new File(context.getCacheDir(), "stories15M-q4_0.gguf");
        try (InputStream input = InstrumentationRegistry.getInstrumentation()
                .getContext().getAssets().open("stories15M-q4_0.gguf");
             FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
        assertTrue("Packaged GGUF has incorrect size", destination.length() == 19077344L);
        return destination;
    }
}
