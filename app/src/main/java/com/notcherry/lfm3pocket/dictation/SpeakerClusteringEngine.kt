package com.notcherry.lfm3pocket.dictation

import kotlin.math.sqrt

/**
 * Pure-Kotlin centroid-linkage Agglomerative Hierarchical Clustering (AHC) on
 * L2-normalized embeddings and conservative cross-session cosine voiceprint matcher
 * for dynamic, unknown speaker counts.
 *
 * Uses an incrementally maintained similarity matrix so merging runs in O(n^2)
 * instead of recomputing all centroids and pairs per iteration.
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

    private class MutableCluster(
        val members: MutableList<Int>,
        val sumVec: FloatArray,
        var centroid: FloatArray,
        var active: Boolean = true,
    )

    /**
     * Clusters clean non-overlapping speaker embeddings via centroid-linkage AHC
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
            !seg.isOverlap && seg.effectiveDurationMs >= minCleanSegmentMs && seg.embedding.isNotEmpty()
        }

        val seedIndices = if (cleanIndices.isNotEmpty()) cleanIndices else embeddings.indices.filter {
            embeddings[it].embedding.isNotEmpty()
        }
        if (seedIndices.isEmpty()) {
            return ClusterResult(emptyList(), emptyMap(), emptyMap())
        }

        val normalized = embeddings.map { l2Normalize(it.embedding) }
        val n = seedIndices.size
        val clusters = Array(n) { i ->
            val idx = seedIndices[i]
            val v = normalized[idx]
            MutableCluster(
                members = mutableListOf(idx),
                sumVec = v.copyOf(),
                centroid = v.copyOf(),
            )
        }

        // Maintain upper-triangular similarity matrix (sim[i * n + j] for i < j).
        val simMatrix = FloatArray(n * n) { Float.NEGATIVE_INFINITY }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val s = dotNormalized(clusters[i].centroid, clusters[j].centroid)
                simMatrix[i * n + j] = s
                simMatrix[j * n + i] = s
            }
        }

        var activeCount = n
        while (activeCount > 1) {
            var bestI = -1
            var bestJ = -1
            var bestSim = Float.NEGATIVE_INFINITY
            for (i in 0 until n) {
                if (!clusters[i].active) continue
                val rowOff = i * n
                for (j in i + 1 until n) {
                    if (!clusters[j].active) continue
                    val sim = simMatrix[rowOff + j]
                    if (sim > bestSim) {
                        bestSim = sim
                        bestI = i
                        bestJ = j
                    }
                }
            }
            if (bestSim < clusterSimilarityThreshold || bestI < 0) break

            // Merge bestJ into bestI and update only row/col bestI.
            val dst = clusters[bestI]
            val src = clusters[bestJ]
            dst.members.addAll(src.members)
            if (dst.sumVec.size == src.sumVec.size) {
                for (d in dst.sumVec.indices) dst.sumVec[d] += src.sumVec[d]
            }
            dst.centroid = l2Normalize(dst.sumVec)
            src.active = false
            activeCount--

            val dstRow = bestI * n
            for (k in 0 until n) {
                if (k == bestI || !clusters[k].active) continue
                val s = dotNormalized(dst.centroid, clusters[k].centroid)
                simMatrix[dstRow + k] = s
                simMatrix[k * n + bestI] = s
            }
        }

        // Order active clusters deterministically by earliest speech onset.
        val activeClusters = clusters.filter { it.active }
            .sortedBy { c -> c.members.minOf { embeddings[it].startMs } }

        val finalCentroids = LinkedHashMap<String, FloatArray>()
        val assignedClusterByIndex = HashMap<Int, String>()
        activeClusters.forEachIndexed { idx, cluster ->
            val spkId = "speaker_${idx + 1}"
            finalCentroids[spkId] = cluster.centroid
            for (m in cluster.members) {
                assignedClusterByIndex[m] = spkId
            }
        }

        // Assign any short or overlap segments to their nearest centroid.
        for (i in embeddings.indices) {
            if (i in assignedClusterByIndex) continue
            val vec = normalized[i]
            val nearest = finalCentroids.entries.maxByOrNull { dotNormalized(vec, it.value) }?.key
                ?: "speaker_1"
            assignedClusterByIndex[i] = nearest
        }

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
                val sim = dotNormalized(normC, normP)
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

    /** True cosine similarity that safely handles arbitrary (unnormalized) vectors. */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        return dotNormalized(l2Normalize(a), l2Normalize(b))
    }

    internal fun dotNormalized(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        for (i in a.indices) dot += (a[i] * b[i]).toDouble()
        return dot.toFloat()
    }
}
