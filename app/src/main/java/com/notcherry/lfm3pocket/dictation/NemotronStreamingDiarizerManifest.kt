package com.notcherry.lfm3pocket.dictation

/**
 * Pinned Hugging Face revision, byte counts, and SHA-256 digests for **NVIDIA Nemotron-3
 * Diarization INT8** — 100M-param streaming Sortformer tracking up to **8 simultaneous
 * speakers** in arrival order with persistent speaker cache and 80 ms frame resolution.
 *
 * Weights: NVIDIA `nvidia/Nemotron-3-Diarization` (OpenMDW-1.1).
 * ONNX INT8 export: `joosthel/Nemotron-3-Diarization-ONNX` (OpenMDW-1.1).
 */
object NemotronStreamingDiarizerManifest {
    const val HF_REPO = "joosthel/Nemotron-3-Diarization-ONNX"
    const val HF_REVISION = "4a911fc3ca821b76a99fffd5ce5135bd1efca540"
    const val REVISION_PIN = "nemotron-3-diarization-int8:$HF_REVISION"
    const val BASE_URL = "https://huggingface.co/$HF_REPO/resolve/$HF_REVISION/"

    data class Artifact(
        val fileName: String,
        val expectedBytes: Long,
        val sha256: String,
    ) {
        fun downloadUrl(): String = "$BASE_URL$fileName"
    }

    val MODEL = Artifact(
        fileName = "model.int8.onnx",
        expectedBytes = 103_726_888L,
        sha256 = "17fd04215d655d2feee413a44f96e57d4ebd96cdd9cdbdf8c26da266e08bc835",
    )
    val CONSTANTS = Artifact(
        fileName = "constants.npz",
        expectedBytes = 6_244L,
        sha256 = "fd49737a61e90e1990f4e90a3c0088f2f3ef649860ecdaa4abc76ad2428876df",
    )

    val ALL_ARTIFACTS: List<Artifact> = listOf(CONSTANTS, MODEL)

    val TOTAL_BYTES: Long = ALL_ARTIFACTS.sumOf { it.expectedBytes }

    /** Require ~140 MB free space (~104 MB pack + safety margin). */
    const val REQUIRED_FREE_BYTES: Long = 140L * 1024L * 1024L
}
