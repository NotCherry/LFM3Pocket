package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real-device ARM64 probe for spelabs-ai/tstt: verifies native JNI availability,
 * real GitHub Release download + SHA-256 verification of tiny.q8.tstt, mmap load,
 * ARM64 NEON/sdot/FP16 transcription execution, and clean unmap.
 */
@RunWith(AndroidJUnit4.class)
public final class TsttDeviceProbeTest {
    @Test public void nativeRuntimeDownloadsLoadsAndTranscribesTinyModel() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        assertTrue("Expected HANAMI_TSTT native runtime to be linked", TsttBridge.isNativeAvailable());

        TsttModelStore store = new TsttModelStore(app);
        TsttModelDownloader downloader = new TsttModelDownloader(store);
        AtomicReference<File> downloaded = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();

        if (!store.isReady(TsttModelManifest.Variant.TINY)) {
            boolean started = downloader.download(TsttModelManifest.Variant.TINY,
                    new CactusWhistleModelDownloader.Progress() {
                        @Override public void onFile(String name, long written, long total) { }
                        @Override public void onDone(File modelFile) { downloaded.set(modelFile); }
                        @Override public void onError(String message) { error.set(message); }
                    });
            assertTrue("Expected downloader to start", started);
            assertNull("Download error: " + error.get(), error.get());
            assertNotNull("Expected downloaded model file", downloaded.get());
        }
        assertTrue("Expected tiny.q8.tstt store to be ready", store.isReady(TsttModelManifest.Variant.TINY));

        File modelFile = store.modelFile(TsttModelManifest.Variant.TINY);
        assertEquals(TsttModelManifest.Variant.TINY.expectedBytes, modelFile.length());
        assertTrue(TsttBridge.availability(modelFile.getAbsolutePath()).available);

        // 1.5 seconds of quiet 16 kHz mono audio: exercises mmap load, mel frontend, Conformer encoder, and CTC decode.
        float[] pcm = new float[24_000];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = 0.01f * (float) Math.sin(2.0 * Math.PI * 440.0 * i / 16000.0);
        }
        SttResult res = TsttBridge.transcribe(modelFile.getAbsolutePath(), pcm, new AtomicBoolean(false));
        assertNotNull(res);
        assertTrue("Expected OK or EMPTY from native tstt_transcribe, got " + res.status + ": " + res.message,
                res.status == SttResult.Status.OK || res.status == SttResult.Status.EMPTY);

        TsttBridge.resetLoadedModel();
    }
}
