package com.notcherry.lfm3pocket;

import org.junit.Test;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public final class ExternalModelStoreTest {
    @Test public void serializesPersistableUriEntriesAcrossRestarts() {
        List<ExternalModelStore.Entry> entries = Arrays.asList(
                new ExternalModelStore.Entry("content://com.android.externalstorage.documents/document/primary%3AModels%2Fmodel.gguf",
                        "model.gguf", false),
                new ExternalModelStore.Entry("content://com.android.externalstorage.documents/document/primary%3AModels%2Fmmproj.gguf",
                        "mmproj.gguf", true));
        String json = ExternalModelStore.serialize(entries);
        List<ExternalModelStore.Entry> restored = ExternalModelStore.deserialize(json);
        assertEquals(2, restored.size());
        assertEquals(entries.get(0).uri, restored.get(0).uri);
        assertEquals("model.gguf", restored.get(0).displayName);
        assertFalse(restored.get(0).projector);
        assertTrue(restored.get(1).projector);
        assertTrue(ExternalModelStore.deserialize("{not-json").isEmpty());
        assertTrue(ExternalModelStore.deserialize("").isEmpty());
    }

    @Test public void stagesStreamWhenPathCannotBeReopenedReadOnly() throws Exception {
        File source = Files.createTempFile("ext-proj-src", ".gguf").toFile();
        File stageDir = Files.createTempDirectory("ext-proj-stage").toFile();
        Set<PosixFilePermission> rwOwner = PosixFilePermissions.fromString("rw-------");
        byte[] payload = "GGUF-projector-bytes-12345".getBytes(StandardCharsets.UTF_8);
        Files.write(source.toPath(), payload);
        File staged = null;
        try {
            assertTrue(ExternalModelStore.canReopenPathReadOnly(source.getAbsolutePath()));
            assertFalse(ExternalModelStore.canReopenPathReadOnly(null));
            assertFalse(ExternalModelStore.canReopenPathReadOnly(new File(stageDir, "missing.gguf").getAbsolutePath()));

            try (FileInputStream openStream = new FileInputStream(source)) {
                Files.setPosixFilePermissions(source.toPath(), Collections.emptySet());
                assertFalse("chmod 0000 path must not be reopenable",
                        ExternalModelStore.canReopenPathReadOnly(source.getAbsolutePath()));

                staged = ExternalModelStore.stageStreamToCache(openStream, stageDir);
                assertTrue(staged.isFile());
                assertTrue(ExternalModelStore.canReopenPathReadOnly(staged.getAbsolutePath()));
                assertArrayEquals(payload, Files.readAllBytes(staged.toPath()));
            }
        } finally {
            if (staged != null) staged.delete();
            try { Files.setPosixFilePermissions(source.toPath(), rwOwner); } catch (Exception ignored) { }
            source.delete();
            stageDir.delete();
        }
    }
}
