package com.notcherry.lfm3pocket;

import org.junit.After;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TsttBridgeTest {
    @After public void clearHook() {
        TsttBridge.testHook = null;
        TsttBridge.resetLoadedModel();
    }

    @Test public void testHookOverridesAvailabilityAndTranscription() {
        TsttBridge.testHook = new TsttBridge.TestHook() {
            @Override public SttAvailability availability(String modelPath) {
                return modelPath != null && modelPath.endsWith(".tstt")
                        ? SttAvailability.ready()
                        : SttAvailability.unavailable("missing");
            }
            @Override public SttResult transcribe(String modelPath, float[] pcm16kMono, AtomicBoolean cancelled) {
                if (cancelled != null && cancelled.get()) return SttResult.cancelled();
                return SttResult.ok("hello world");
            }
        };

        assertTrue(TsttBridge.isNativeAvailable());
        assertTrue(TsttBridge.availability("/tmp/tiny.q8.tstt").available);
        assertFalse(TsttBridge.availability("").available);
        SttResult res = TsttBridge.transcribe("/tmp/tiny.q8.tstt", new float[] { 0.1f, -0.1f }, new AtomicBoolean(false));
        assertEquals(SttResult.Status.OK, res.status);
        assertEquals("hello world", res.text);
        SttResult cancelled = TsttBridge.transcribe("/tmp/tiny.q8.tstt", new float[] { 0.1f }, new AtomicBoolean(true));
        assertEquals(SttResult.Status.CANCELLED, cancelled.status);
    }
}
