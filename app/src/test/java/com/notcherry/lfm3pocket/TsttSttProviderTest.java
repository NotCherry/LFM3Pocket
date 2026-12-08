package com.notcherry.lfm3pocket;

import org.junit.Test;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;

public final class TsttSttProviderTest {
    @Test public void reportsModeAndHandlesNullContextAndCancellation() {
        TsttSttProvider provider = new TsttSttProvider();
        assertEquals(SpeechInputMode.TSTT_STT, provider.mode());
        assertEquals("tstt STT", provider.displayName(null));

        SttResult cancelled = provider.transcribe(null, null, new AtomicBoolean(true));
        assertEquals(SttResult.Status.CANCELLED, cancelled.status);

        SttResult noCtx = provider.transcribe(null, new File("dummy.wav"), new AtomicBoolean(false));
        assertEquals(SttResult.Status.UNAVAILABLE, noCtx.status);
    }
}
