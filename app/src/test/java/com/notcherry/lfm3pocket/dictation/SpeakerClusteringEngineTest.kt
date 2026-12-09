package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerClusteringEngineTest {

    @Test
    fun separatesDistinctSpeakersDynamicallyAndMergesMatchingOnes() {
        val spkA1 = floatArrayOf(1f, 0f, 0f, 0f)
        val spkA2 = floatArrayOf(0.98f, 0.1f, 0f, 0f)
        val spkB1 = floatArrayOf(0f, 1f, 0f, 0f)
        val spkC1 = floatArrayOf(0f, 0f, 1f, 0f)

        val input = listOf(
            SpeakerEmbeddingSegment(0, 2_000, spkA1),
            SpeakerEmbeddingSegment(2_500, 4_500, spkB1),
            SpeakerEmbeddingSegment(5_000, 7_000, spkA2),
            SpeakerEmbeddingSegment(7_500, 9_500, spkC1),
        )

        val result = SpeakerClusteringEngine.cluster(input)
        assertEquals(3, result.centroids.size)
        assertEquals(4, result.segments.size)
        assertEquals(result.segments[0].speakerId, result.segments[2].speakerId)
        assertEquals("speaker_1", result.segments[0].speakerId)
        assertEquals("speaker_2", result.segments[1].speakerId)
        assertEquals("speaker_3", result.segments[3].speakerId)
    }

    @Test
    fun excludesShortAndOverlapSegmentsFromSeedingNewClusters() {
        val spkA = floatArrayOf(1f, 0f, 0f, 0f)
        val spkB = floatArrayOf(0f, 1f, 0f, 0f)
        val mixedOverlap = floatArrayOf(0.7f, 0.6f, 0f, 0f)
        val shortBackchannel = floatArrayOf(0.1f, 0.95f, 0f, 0f)

        val input = listOf(
            SpeakerEmbeddingSegment(0, 2_500, spkA, isOverlap = false),
            SpeakerEmbeddingSegment(3_000, 5_500, spkB, isOverlap = false),
            SpeakerEmbeddingSegment(6_000, 7_500, mixedOverlap, isOverlap = true),
            SpeakerEmbeddingSegment(8_000, 8_600, shortBackchannel, isOverlap = false),
        )

        val result = SpeakerClusteringEngine.cluster(input)
        assertEquals(2, result.centroids.size)
        assertEquals("speaker_1", result.segments[2].speakerId)
        assertEquals("speaker_2", result.segments[3].speakerId)
    }

    @Test
    fun matchesEnrolledVoiceprintsConservatively() {
        val spkA = floatArrayOf(1f, 0f, 0f, 0f)
        val spkB = floatArrayOf(0f, 1f, 0f, 0f)
        val enrolled = listOf(
            EnrolledVoiceprint("prof_anna", "Anna", floatArrayOf(0.99f, 0.05f, 0f, 0f)),
            EnrolledVoiceprint("prof_other", "Marek", floatArrayOf(0f, 0f, 1f, 0f)),
        )
        val input = listOf(
            SpeakerEmbeddingSegment(0, 2_000, spkA),
            SpeakerEmbeddingSegment(3_000, 5_000, spkB),
        )

        val result = SpeakerClusteringEngine.cluster(input, enrolledProfiles = enrolled)
        assertEquals(1, result.matchedProfiles.size)
        assertEquals("Anna", result.matchedProfiles["speaker_1"]?.displayName)
        assertTrue("speaker_2" !in result.matchedProfiles)
    }

    @Test
    fun publicCosineSimilarityHandlesUnnormalizedVectors() {
        val a = floatArrayOf(10f, 0f, 0f)
        val b = floatArrayOf(5f, 0f, 0f)
        val c = floatArrayOf(0f, 7f, 0f)
        assertEquals(1.0f, SpeakerClusteringEngine.cosineSimilarity(a, b), 1e-5f)
        assertEquals(0.0f, SpeakerClusteringEngine.cosineSimilarity(a, c), 1e-5f)
    }

    @Test
    fun incrementalClusteringHandlesLargeSegmentCountsFast() {
        val input = (0 until 200).map { i ->
            val spk = i % 3
            val vec = FloatArray(16) { d -> if (d == spk) 1.0f else 0.02f }
            SpeakerEmbeddingSegment(i * 2_000L, i * 2_000L + 1_500L, vec)
        }
        val result = SpeakerClusteringEngine.cluster(input)
        assertEquals(3, result.centroids.size)
        assertEquals(200, result.segments.size)
    }
}
