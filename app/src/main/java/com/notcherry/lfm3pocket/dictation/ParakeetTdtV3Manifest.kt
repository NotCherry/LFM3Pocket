package com.notcherry.lfm3pocket.dictation

/**
 * Pinned Hugging Face revision and SHA-256 digests for the optional offline
 * NVIDIA Parakeet TDT 0.6B v3 INT8 ONNX model pack (Polish + 24 other European
 * languages, punctuation, capitalization, automatic language detection; ADR 0065).
 *
 * Weights: NVIDIA `nvidia/parakeet-tdt-0.6b-v3` (CC-BY-4.0).
 * ONNX export: `k2-fsa/sherpa-onnx` (`csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8`, Apache-2.0).
 */
object ParakeetTdtV3Manifest {
    const val HF_REPO = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
    const val HF_REVISION = "ed5d745623472f97cfc2e6c2916ee248798fc5a8"
    const val REVISION_PIN = "parakeet-tdt-0.6b-v3-int8:$HF_REVISION"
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
        expectedBytes = 652_282_294L,
        sha256 = "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479",
    )
    val DECODER = Artifact(
        fileName = "decoder.int8.onnx",
        expectedBytes = 11_845_274L,
        sha256 = "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
    )
    val JOINER = Artifact(
        fileName = "joiner.int8.onnx",
        expectedBytes = 6_355_277L,
        sha256 = "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
    )
    val TOKENS = Artifact(
        fileName = "tokens.txt",
        expectedBytes = 93_939L,
        sha256 = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
    )

    val ALL_ARTIFACTS: List<Artifact> = listOf(TOKENS, JOINER, DECODER, ENCODER)

    val TOTAL_BYTES: Long = ALL_ARTIFACTS.sumOf { it.expectedBytes }

    /** Require ~750 MB usable space before starting download (~671 MB pack + safety margin). */
    const val REQUIRED_FREE_BYTES: Long = 750L * 1024L * 1024L
}
