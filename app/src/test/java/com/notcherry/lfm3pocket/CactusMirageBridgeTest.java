package com.notcherry.lfm3pocket;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CactusMirageBridgeTest {
    @After public void clearHook() {
        CactusMirageBridge.testHook = null;
        CactusMirageBridge.resetLoadedModel();
        CactusWhistleBridge.resetLoadedModel();
    }

    @Test public void testHookDelegatesAvailabilityAndDescribe() {
        MirageRecord record = new MirageRecord(
                null, Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), null);
        CactusMirageBridge.testHook = new CactusMirageBridge.TestHook() {
            @Override public MirageAvailability availability(String modelPath) {
                return MirageAvailability.ready();
            }
            @Override public MirageDescribeResult describe(
                    String modelPath, ByteBuffer rgb, int width, int height,
                    String optionsJson, String language, String keywords) {
                assertEquals(2, width);
                assertEquals(1, height);
                assertEquals("pl", language);
                return new MirageDescribeResult.Success(record);
            }
        };
        assertTrue(CactusMirageBridge.isNativeAvailable());
        assertTrue(CactusMirageBridge.availability("/fake/mirage.cact").available);
        MirageDescribeResult result = CactusMirageBridge.describe(
                "/fake/mirage.cact", new byte[6], 2, 1, "{}", "pl", "");
        assertTrue(result instanceof MirageDescribeResult.Success);
    }

    @Test public void unavailableWithoutNativeRuntime() {
        // JVM unit tests have no liblfm3pocket: the bridge must report a typed
        // unavailable state instead of throwing UnsatisfiedLinkError.
        assertFalse(CactusMirageBridge.isNativeAvailable());
        assertFalse(CactusMirageBridge.availability("/fake/mirage.cact").available);
        MirageDescribeResult result = CactusMirageBridge.describe(
                "/fake/mirage.cact", new byte[3], 1, 1, "{}", "en", "");
        assertTrue(result instanceof MirageDescribeResult.Unavailable);
    }

    @Test public void loadGenerationInvalidatesSiblingCache() {
        long before = CactusRuntimeLock.currentGeneration();
        long after = CactusRuntimeLock.markLoaded();
        assertEquals(before + 1, after);
        assertEquals(after, CactusRuntimeLock.currentGeneration());
    }

    @Test public void storePartialUsesManifestName() throws Exception {
        File dir = Files.createTempDirectory("mirage-store").toFile();
        CactusMirageModelStore store = new CactusMirageModelStore(dir);
        assertEquals(CactusMirageModelManifest.FILE_NAME + ".partial",
                store.partialFile().getName());
        assertEquals(dir, store.partialFile().getParentFile());
        assertFalse(store.isReady());
    }
}
