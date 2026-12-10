package com.notcherry.lfm3pocket.dictation

/**
 * Pinned Hugging Face revision, byte counts, and SHA-256 digests for **NVIDIA Nemotron 3.5
 * ASR Streaming 0.6B INT8 (560 ms)** — cache-aware FastConformer-RNNT supporting 40
 * language-locales including Polish (`pl-PL`) with native punctuation and capitalization.
 *
 * Weights: NVIDIA `nvidia/nemotron-3.5-asr-streaming-0.6b` (OpenMDW-1.1).
 * ONNX export: `k2-fsa/sherpa-onnx` (Apache-2.0).
 */
object NemotronStreamingAsrManifest {
    const val HF_REPO = "csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11"
    const val HF_REVISION = "ab43d895f5985b1bbab8b6eac8607fcdc05343f3"
    const val REVISION_PIN = "nemotron-3.5-asr-streaming-560ms-int8:$HF_REVISION"
    const val BASE_URL = "https://huggingface.co/$HF_REPO/resolve/$HF_REVISION/"

    data class Artifact(
        val fileName: String,
        val expectedBytes: Long,
        val sha256: String,
    ) {
        fun downloadUrl(): String = "$BASE_URL$fileName"
    }

    val ENCODER = Artifact(
        fileName = "encoder.int8.onnx",
        expectedBytes = 657_601_403L,
        sha256 = "012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68",
    )
    val DECODER = Artifact(
        fileName = "decoder.int8.onnx",
        expectedBytes = 14_978_075L,
        sha256 = "19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0",
    )
    val JOINER = Artifact(
        fileName = "joiner.int8.onnx",
        expectedBytes = 9_504_438L,
        sha256 = "4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce",
    )
    val TOKENS = Artifact(
        fileName = "tokens.txt",
        expectedBytes = 131_440L,
        sha256 = "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a",
    )

    val ALL_ARTIFACTS: List<Artifact> = listOf(TOKENS, JOINER, DECODER, ENCODER)

    val TOTAL_BYTES: Long = ALL_ARTIFACTS.sumOf { it.expectedBytes }

    /** Require ~760 MB free space (~682 MB pack + safety margin). */
    const val REQUIRED_FREE_BYTES: Long = 760L * 1024L * 1024L
}
