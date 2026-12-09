package com.notcherry.lfm3pocket;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TsttModelManifestTest {
    @Test public void releaseBaseAndVariantsArePinned() {
        assertTrue(TsttModelManifest.RELEASE_BASE.startsWith("https://github.com/spelabs-ai/tstt/releases/download/"));
        assertFalse(TsttModelManifest.RELEASE_TAG.trim().isEmpty());
        for (TsttModelManifest.Variant v : TsttModelManifest.Variant.values()) {
            assertTrue(v.fileName.endsWith(".tstt"));
            assertTrue(v.expectedBytes > 1_000_000L);
            assertEquals(64, v.sha256.length());
            assertTrue(v.downloadUrl().endsWith("/" + v.fileName));
            assertTrue(v.revisionPin().startsWith(TsttModelManifest.RELEASE_TAG + ":"));
        }
    }

    @Test public void variantFromWireDefaultsToTiny() {
        assertEquals(TsttModelManifest.Variant.TINY, TsttModelManifest.Variant.fromWire(null));
        assertEquals(TsttModelManifest.Variant.TINY, TsttModelManifest.Variant.fromWire(""));
        assertEquals(TsttModelManifest.Variant.TINY, TsttModelManifest.Variant.fromWire("unknown"));
        assertEquals(TsttModelManifest.Variant.TINY, TsttModelManifest.Variant.fromWire("tiny"));
        assertEquals(TsttModelManifest.Variant.ACCURATE, TsttModelManifest.Variant.fromWire("accurate"));
        assertEquals(TsttModelManifest.Variant.ACCURATE, TsttModelManifest.Variant.fromWire("ACCURATE"));
    }
}
