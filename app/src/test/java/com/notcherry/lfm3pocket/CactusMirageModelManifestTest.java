package com.notcherry.lfm3pocket;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CactusMirageModelManifestTest {
    @Test
    public void pinsExactRevisionHashSizeAndFile() {
        // Verified 2026-12-20 by downloading the pinned file and hashing it.
        assertEquals("Cactus-Compute/mirage", CactusMirageModelManifest.HF_REPO);
        assertEquals("3d03cee88c0acbe4e71b94b567ab14e6e55f40c9",
                CactusMirageModelManifest.HF_REVISION);
        assertEquals("mirage.cact", CactusMirageModelManifest.FILE_NAME);
        assertEquals("4249a0f7515272ff76b9414bec17d7e7daf84b15b66c7fb4f17fce1e66f9f237",
                CactusMirageModelManifest.SHA256);
        assertEquals(21_611_043L, CactusMirageModelManifest.EXPECTED_BYTES);
        assertTrue(CactusMirageModelManifest.HF_BASE.contains(
                CactusMirageModelManifest.HF_REVISION));
        assertTrue(CactusMirageModelManifest.HF_BASE.endsWith("/"));
    }
}
