package com.notcherry.lfm3pocket;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class TsttModelDownloaderContractTest {
    @After public void tearDown() {
        TsttModelDownloader.resetInFlightForTests();
        TsttModelDownloader.clearBoundUiForTests();
        TsttModelDownloader.resetPendingBackgroundErrorForTests();
    }

    @Test public void downloadSuccessInstallsAtomicallyAndMarksReady() throws Exception {
        File dir = Files.createTempDirectory("tstt-dl-ok").toFile();
        TsttModelStore store = new TsttModelStore(dir);
        TsttModelDownloader downloader = new TsttModelDownloader(store,
                (variant, target, progress, clock, cancel) -> {
                    try (FileOutputStream out = new FileOutputStream(target)) {
                        out.write(new byte[1_050_000]);
                    }
                    if (progress != null) progress.onFile(variant.fileName, 1_050_000, 1_050_000);
                },
                () -> 1000L);

        AtomicReference<File> doneFile = new AtomicReference<>();
        boolean started = downloader.download(TsttModelManifest.Variant.TINY, new CactusWhistleModelDownloader.Progress() {
            @Override public void onFile(String name, long written, long total) { }
            @Override public void onDone(File modelFile) { doneFile.set(modelFile); }
            @Override public void onError(String message) { }
        });

        assertTrue(started);
        assertNotNull(doneFile.get());
        assertEquals(store.modelFile(TsttModelManifest.Variant.TINY), doneFile.get());
        assertTrue(store.isReady(TsttModelManifest.Variant.TINY));
        assertFalse(store.partialFile(TsttModelManifest.Variant.TINY).exists());
    }

    @Test public void downloadFailureDiscardsPartialAndStoresBackgroundError() throws Exception {
        File dir = Files.createTempDirectory("tstt-dl-fail").toFile();
        TsttModelStore store = new TsttModelStore(dir);
        TsttModelDownloader downloader = new TsttModelDownloader(store,
                (variant, target, progress, clock, cancel) -> {
                    try (FileOutputStream out = new FileOutputStream(target)) {
                        out.write(new byte[] { 1, 2, 3 });
                    }
                    throw new IllegalStateException("SHA-256 mismatch");
                },
                () -> 1000L);

        AtomicReference<String> err = new AtomicReference<>();
        downloader.download(TsttModelManifest.Variant.ACCURATE, new CactusWhistleModelDownloader.Progress() {
            @Override public void onFile(String name, long written, long total) { }
            @Override public void onDone(File modelFile) { }
            @Override public void onError(String message) { err.set(message); }
        });

        assertEquals("SHA-256 mismatch", err.get());
        assertEquals("SHA-256 mismatch", TsttModelDownloader.consumePendingBackgroundError());
        assertFalse(store.partialFile(TsttModelManifest.Variant.ACCURATE).exists());
        assertFalse(store.isReady(TsttModelManifest.Variant.ACCURATE));
    }
}
