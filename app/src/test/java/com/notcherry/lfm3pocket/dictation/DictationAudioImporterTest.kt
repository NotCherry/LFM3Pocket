package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DictationAudioImporterTest {

    private fun shortsToLeBytes(vararg samples: Short): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort(s)
        return bb.array()
    }

    @Test
    fun downmixesStereoToMonoAtTargetSampleRate() {
        val stereo = shortsToLeBytes(
            1000, 3000, // avg = 2000
            -4000, 0, // avg = -2000
            32000, 32000, // avg = 32000
        )
        val out = DictationAudioImporter.downmixAndResampleTo16kMono(
            pcm16Le = stereo,
            srcSampleRate = 16_000,
            srcChannels = 2,
        )
        assertEquals(3, out.size)
        assertEquals(2000.toShort(), out[0])
        assertEquals((-2000).toShort(), out[1])
        assertEquals(32000.toShort(), out[2])
    }

    @Test
    fun downsamples48kHzMonoTo16kHz() {
        // 48 frames @ 48 kHz -> 16 frames @ 16 kHz
        val samples = ShortArray(48) { i -> (i * 100).toShort() }
        val bytes = shortsToLeBytes(*samples)
        val out = DictationAudioImporter.downmixAndResampleTo16kMono(
            pcm16Le = bytes,
            srcSampleRate = 48_000,
            srcChannels = 1,
        )
        assertEquals(16, out.size)
        assertEquals(0.toShort(), out[0])
        assertEquals(300.toShort(), out[1])
        assertEquals(4500.toShort(), out[15])
    }

    @Test
    fun upsamples8kHzMonoTo16kHzWithLinearInterpolation() {
        val bytes = shortsToLeBytes(0, 1000, 2000, 3000)
        val out = DictationAudioImporter.downmixAndResampleTo16kMono(
            pcm16Le = bytes,
            srcSampleRate = 8_000,
            srcChannels = 1,
        )
        assertEquals(8, out.size)
        assertEquals(0.toShort(), out[0])
        assertEquals(500.toShort(), out[1])
        assertEquals(1000.toShort(), out[2])
        assertEquals(1500.toShort(), out[3])
    }

    @Test
    fun returnsEmptyOnInvalidOrEmptyInput() {
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(0), 16_000, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(1), 16_000, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(4), 0, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(4), 16_000, 0).isEmpty())
    }

    @Test
    fun stripAudioExtensionPreservesPolishNamesAndHandlesFallback() {
        assertEquals("Spotkanie zespołu", DictationAudioImporter.stripAudioExtension("Spotkanie zespołu.m4a", "Fallback"))
        assertEquals("recording.v2", DictationAudioImporter.stripAudioExtension("recording.v2.wav", "Fallback"))
        assertEquals("Fallback", DictationAudioImporter.stripAudioExtension("   ", "Fallback"))
    }
}
