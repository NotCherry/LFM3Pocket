package com.notcherry.lfm3pocket;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class TsttModelStoreTest {
    @Test public void partialFileUsesVariantFileName() throws Exception {
        File dir = Files.createTempDirectory("tstt-store").toFile();
        TsttModelStore store = new TsttModelStore(dir);
        assertEquals(TsttModelManifest.Variant.TINY.fileName + ".partial",
                store.partialFile(TsttModelManifest.Variant.TINY).getName());
        assertEquals(TsttModelManifest.Variant.ACCURATE.fileName + ".partial",
                store.partialFile(TsttModelManifest.Variant.ACCURATE).getName());
        assertEquals(dir, store.partialFile(TsttModelManifest.Variant.TINY).getParentFile());
    }

    @Test public void markCompleteTracksVariantAndClearsOldVariant() throws Exception {
        File dir = Files.createTempDirectory("tstt-store-ready").toFile();
        TsttModelStore store = new TsttModelStore(dir);
        assertFalse(store.isAnyReady());
        assertNull(store.readyModelFile());

        File tiny = store.modelFile(TsttModelManifest.Variant.TINY);
        writeDummyModel(tiny, 1_100_000);
        store.markComplete(TsttModelManifest.Variant.TINY);
        assertTrue(store.isReady(TsttModelManifest.Variant.TINY));
        assertFalse(store.isReady(TsttModelManifest.Variant.ACCURATE));
        assertEquals(tiny, store.readyModelFile());

        File accurate = store.modelFile(TsttModelManifest.Variant.ACCURATE);
        writeDummyModel(accurate, 1_100_000);
        store.markComplete(TsttModelManifest.Variant.ACCURATE);
        assertTrue(store.isReady(TsttModelManifest.Variant.ACCURATE));
        assertFalse(tiny.exists());
        assertEquals(accurate, store.readyModelFile());

        store.clear();
        assertFalse(store.isAnyReady());
        assertFalse(accurate.exists());
        assertNull(store.readyModelFile());
    }

    @Test public void clearPreservesUserProvidedFilesOutsideManagedNames() throws Exception {
        File dir = Files.createTempDirectory("tstt-store-custom").toFile();
        TsttModelStore store = new TsttModelStore(dir);
        File custom = new File(dir, "my-custom.tstt");
        writeDummyModel(custom, 1024);
        store.clear();
        assertTrue("Custom user-picked .tstt must not be deleted by managed clear()", custom.exists());
        assertNotNull(store.directory());
    }

    private static void writeDummyModel(File file, int bytes) throws Exception {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[bytes]);
        }
    }
}
