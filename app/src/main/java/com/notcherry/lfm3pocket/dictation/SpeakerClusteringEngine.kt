package com.notcherry.lfm3pocket.dictation

import kotlin.math.sqrt

/**
 * Pure-Kotlin Agglomerative Hierarchical Clustering (AHC) and cross-session
 * cosine voiceprint matcher for dynamic, unknown speaker counts.
 */
object SpeakerClusteringEngine {
    const val DEFAULT_MIN_SEGMENT_MS = 1_200L
    const val DEFAULT_CLUSTER_COSINE_THRESHOLD = 0.65f
    const val DEFAULT_ENROLLMENT_COSINE_THRESHOLD = 0.72f

    data class ClusterResult(
        val segments: List<DiarizationSegment>,
        val centroids: Map<String, FloatArray>,
        val matchedProfiles: Map<String, EnrolledVoiceprint>,
    )

    /**
     * Clusters clean non-overlapping speaker embeddings via average-linkage AHC
     * in L2-normalized cosine space, then assigns short/overlap segments to
     * their nearest centroid.
     */
    fun cluster(
        embeddings: List<SpeakerEmbeddingSegment>,
        enrolledProfiles: List<EnrolledVoiceprint> = emptyList(),
        minCleanSegmentMs: Long = DEFAULT_MIN_SEGMENT_MS,
        clusterSimilarityThreshold: Float = DEFAULT_CLUSTER_COSINE_THRESHOLD,
        enrollmentSimilarityThreshold: Float = DEFAULT_ENROLLMENT_COSINE_THRESHOLD,
    ): ClusterResult {
        if (embeddings.isEmpty()) {
            return ClusterResult(emptyList(), emptyMap(), emptyMap())
        }

        val cleanIndices = embeddings.indices.filter { idx ->
            val seg = embeddings[idx]
            !seg.isOverlap && seg.durationMs >= minCleanSegmentMs && seg.embedding.isNotEmpty()
        }

        val seedIndices = if (cleanIndices.isNotEmpty()) cleanIndices else embeddings.indices.filter {
            embeddings[it].embedding.isNotEmpty()
        }
        if (seedIndices.isEmpty()) {
            return ClusterResult(emptyList(), emptyMap(), emptyMap())
        }

        val normalized = embeddings.map { l2Normalize(it.embedding) }

        // Start each clean segment in its own cluster and greedily merge the most similar pair
        // while cosine similarity >= clusterSimilarityThreshold.
        val clusters = seedIndices.map { mutableListOf(it) }.toMutableList()
        while (clusters.size > 1) {
            var bestI = -1
            var bestJ = -1
            var bestSim = -1f
            val centroids = clusters.map { computeCentroid(it, normalized) }
            for (i in 0 until clusters.size) {
                for (j in i + 1 until clusters.size) {
                    val sim = cosineSimilarity(centroids[i], centroids[j])
                    if (sim > bestSim) {
                        bestSim = sim
                        bestI = i
                        bestJ = j
                    }
                }
            }
            if (bestSim < clusterSimilarityThreshold || bestI < 0) break
            clusters[bestI].addAll(clusters[bestJ])
            clusters.removeAt(bestJ)
        }

        // Order clusters deterministically by earliest speech onset
        clusters.sortBy { cluster -> cluster.minOf { embeddings[it].startMs } }

        val finalCentroids = LinkedHashMap<String, FloatArray>()
        val assignedClusterByIndex = HashMap<Int, String>()
        clusters.forEachIndexed { idx, memberIndices ->
            val spkId = "speaker_${idx + 1}"
            finalCentroids[spkId] = computeCentroid(memberIndices, normalized)
            for (m in memberIndices) {
                assignedClusterByIndex[m] = spkId
            }
        }

        // Assign any short or overlap segments to their nearest centroid
        for (i in embeddings.indices) {
            if (i in assignedClusterByIndex) continue
            val vec = normalized[i]
            val nearest = finalCentroids.entries.maxByOrNull { cosineSimilarity(vec, it.value) }?.key
                ?: "speaker_1"
            assignedClusterByIndex[i] = nearest
        }

        // Conservative 1-to-1 cross-session voiceprint matching
        val matchedProfiles = matchEnrolledProfiles(
            centroids = finalCentroids,
            enrolled = enrolledProfiles,
            threshold = enrollmentSimilarityThreshold,
        )

        val diarizationSegments = embeddings.indices.map { idx ->
            val seg = embeddings[idx]
            DiarizationSegment(
                speakerId = assignedClusterByIndex[idx] ?: "speaker_1",
                startMs = seg.startMs,
                endMs = seg.endMs,
            )
        }.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))

        return ClusterResult(
            segments = diarizationSegments,
            centroids = finalCentroids,
            matchedProfiles = matchedProfiles,
        )
    }

    fun matchEnrolledProfiles(
        centroids: Map<String, FloatArray>,
        enrolled: List<EnrolledVoiceprint>,
        threshold: Float = DEFAULT_ENROLLMENT_COSINE_THRESHOLD,
    ): Map<String, EnrolledVoiceprint> {
        if (centroids.isEmpty() || enrolled.isEmpty()) return emptyMap()
        val normEnrolled = enrolled.map { it to l2Normalize(it.embedding) }
        val candidates = ArrayList<Triple<String, EnrolledVoiceprint, Float>>()
        for ((spkId, centroid) in centroids) {
            val normC = l2Normalize(centroid)
            for ((profile, normP) in normEnrolled) {
                if (normC.size != normP.size || normC.isEmpty()) continue
                val sim = cosineSimilarity(normC, normP)
                if (sim >= threshold) {
                    candidates.add(Triple(spkId, profile, sim))
                }
            }
        }
        candidates.sortByDescending { it.third }
        val usedClusters = HashSet<String>()
        val usedProfiles = HashSet<String>()
        val matches = LinkedHashMap<String, EnrolledVoiceprint>()
        for ((spkId, profile, _) in candidates) {
            if (spkId in usedClusters || profile.profileId in usedProfiles) continue
            matches[spkId] = profile
            usedClusters.add(spkId)
            usedProfiles.add(profile.profileId)
        }
        return matches
    }

    fun l2Normalize(vec: FloatArray): FloatArray {
        if (vec.isEmpty()) return vec
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-8f) return FloatArray(vec.size)
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        for (i in a.indices) dot += (a[i] * b[i]).toDouble()
        return dot.toFloat()
    }

    private fun computeCentroid(indices: List<Int>, normalized: List<FloatArray>): FloatArray {
        val dim = normalized[indices[0]].size
        val acc = FloatArray(dim)
        for (idx in indices) {
            val v = normalized[idx]
            if (v.size == dim) {
                for (d in 0 until dim) acc[d] += v[d]
            }
        }
        return l2Normalize(acc)
    }
}
