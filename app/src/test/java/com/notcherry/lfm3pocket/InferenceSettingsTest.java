package com.notcherry.lfm3pocket;

import org.junit.Test;
import static org.junit.Assert.*;

public class InferenceSettingsTest {
    @Test public void safeDefaultsAndSupportedCustomLimitsAreAvailable(){
        assertEquals(4096, InferenceSettings.DEFAULT.contextTokens);
        assertEquals(4, InferenceSettings.DEFAULT.threads);
        assertEquals(4096, InferenceSettings.DEFAULT.maxTokens); // unlimited within context
        assertFalse(InferenceSettings.DEFAULT.promptLookup);
        assertFalse(InferenceSettings.DEFAULT.gpuOffload);
        assertEquals(GpuBackend.OFF, InferenceSettings.DEFAULT.gpuBackend);
        assertEquals(GpuBackend.OFF, GpuBackend.fromWire(null));
        assertEquals(GpuBackend.OFF, GpuBackend.fromWire("unknown"));
        assertEquals(GpuBackend.VULKAN, GpuBackend.fromWire("VULKAN"));
        assertEquals(GpuBackend.OPENCL, GpuBackend.fromWire(" opencl "));
        assertEquals(GpuBackend.VULKAN, GpuBackend.fromLegacyToggle(true));
        assertEquals(GpuBackend.OFF, GpuBackend.fromLegacyToggle(false));
        assertEquals(0, GpuBackend.OFF.nativeMode());
        assertEquals(1, GpuBackend.VULKAN.nativeMode());
        assertEquals(2, GpuBackend.OPENCL.nativeMode());
        assertEquals("Context 2048 • Threads 2 • Max 128 • Prompt lookup off",
                new InferenceSettings(2048, 2, 128).summary());
        assertEquals("Context 2048 • Threads 2 • Max 128 • Prompt lookup off • GPU offload on",
                new InferenceSettings(2048, 2, 128, false, ReasoningLevel.AUTO, true).summary());
        assertEquals("Context 4096 • Threads 4 • Max 512 • Prompt lookup on • Reasoning low • GPU offload on",
                new InferenceSettings(4096, 4, 512, true, ReasoningLevel.LOW, true).summary());
        InferenceSettings opencl = new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OPENCL);
        assertTrue(opencl.gpuOffload);
        assertEquals(GpuBackend.OPENCL, opencl.gpuBackend);
        assertEquals("Context 4096 • Threads 4 • Max 512 • Prompt lookup off • GPU offload (Adreno OpenCL)",
                opencl.summary());
        new InferenceSettings(8192, 8, 2048);
        new InferenceSettings(8192, 8, 8192); // response may fill the context
        new InferenceSettings(512, 1, 512);
        new InferenceSettings(8448, 4, 128);
        new InferenceSettings(32768, 4, 1024);
        new InferenceSettings(65536, 4, 1024);
        new InferenceSettings(131072, 8, 2048);
        new InferenceSettings(512, 1, 1);
    }

    @Test public void automaticSizingPicksContextFromRamAndUnlimitedResponse(){
        long gib = 1024L * 1024 * 1024;
        assertEquals(4096, InferenceSettings.automaticContextTokens(4 * gib));
        assertEquals(4096, InferenceSettings.automaticContextTokens(0));
        assertEquals(8192, InferenceSettings.automaticContextTokens(6 * gib));
        assertEquals(8192, InferenceSettings.automaticContextTokens(12 * gib));
        InferenceSettings auto = InferenceSettings.automatic(
                12 * gib, 6, true, ReasoningLevel.AUTO, GpuBackend.OFF);
        assertEquals(8192, auto.contextTokens);
        assertEquals(8192, auto.maxTokens);
        assertEquals(6, auto.threads);
        assertTrue(auto.summary().contains("Response unlimited"));
    }

    @Test public void malformedAndUnsafeLimitsAreRejected(){
        int[][] invalid = {{0, 4, 128}, {513, 4, 128}, {131328, 4, 128}, {2048, 0, 128}, {2048, 9, 128},
                {2048, 4, 0}, {4096, 4, 4097}, {-1, -1, -1}};
        for (int[] n : invalid) {
            try {
                new InferenceSettings(n[0], n[1], n[2]);
                fail("Unsafe limits accepted");
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }
}
