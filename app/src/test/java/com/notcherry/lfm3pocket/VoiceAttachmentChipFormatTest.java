package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class VoiceAttachmentChipFormatTest {
    @Test public void headerOnlyOrEmptyWavReturnsBaseLabel() {
        assertEquals("Voice recording", AttachmentImportCoordinator.formatAudioChipLabel("Voice recording", 0L));
        assertEquals("Voice recording", AttachmentImportCoordinator.formatAudioChipLabel("Voice recording", 44L));
        assertEquals("Voice recording", AttachmentImportCoordinator.formatAudioChipLabel("", 44L));
    }

    @Test public void subSecondRecordingRoundsUpToOneSecond() {
        // 8,192 PCM bytes (~0.256s at 16 kHz mono 16-bit) + 44-byte WAV header
        assertEquals("Voice recording · 1s",
                AttachmentImportCoordinator.formatAudioChipLabel("Voice recording", 8236L));
    }

    @Test public void multiSecondAndMinuteRecordingsFormatDuration() {
        assertEquals("Voice recording · 4s",
                AttachmentImportCoordinator.formatAudioChipLabel("Voice recording", 44L + 32000L * 4L));
        assertEquals("Nagranie głosowe · 1m",
                AttachmentImportCoordinator.formatAudioChipLabel("Nagranie głosowe", 44L + 32000L * 60L));
        assertEquals("Voice recording · 1m 5s",
                AttachmentImportCoordinator.formatAudioChipLabel("Voice recording", 44L + 32000L * 65L));
    }
}
