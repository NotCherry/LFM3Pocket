package com.notcherry.lfm3pocket.dictation

/**
 * Pinned revisions, byte counts, and SHA-256 digests for Hanami's optional offline
 * Multi-Speaker Diarization ONNX pack (~34 MB total, ADR 0066):
 *
 * - **Segmentation & Overlap Detection:** `pyannote/segmentation-3.0` (MIT), exported to ONNX by
 *   `k2-fsa/sherpa-onnx` (`csukuangfj/sherpa-onnx-pyannote-segmentation-3-0`, ~5.99 MB).
 * - **Speaker Voiceprint Embeddings:** Alibaba DAMO Academy 3D-Speaker CAM++
 *   (`speech_campplus_sv_zh_en_16k-common_advanced`, Apache-2.0), exported by `k2-fsa/sherpa-onnx`
 *   (~28.28 MB, language-agnostic 192-dim acoustic voiceprint embeddings).
 */
object SpeakerDiarizationManifest {
    const val PYANNOTE_HF_REPO = "csukuangfj/sherpa-onnx-pyannote-segmentation-3-0"
    const val PYANNOTE_HF_REVISION = "9403a6902bb58e3d5ae8c7e77c3422de279db2e0"
    const val REVISION_PIN = "diarization-v1:pyannote3-$PYANNOTE_HF_REVISION+campplus-53cab20b"

    data class Artifact(
        val fileName: String,
        val downloadUrl: String,
        val expectedBytes: Long,
        val sha256: String,
    )

    val SEGMENTATION = Artifact(
        fileName = "pyannote-segmentation-3.0.onnx",
        downloadUrl = "https://huggingface.co/$PYANNOTE_HF_REPO/resolve/$PYANNOTE_HF_REVISION/model.onnx",
        expectedBytes = 5_992_913L,
        sha256 = "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
    )

    val EMBEDDING = Artifact(
        fileName = "3dspeaker_campplus_sv.onnx",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
        expectedBytes = 28_281_165L,
        sha256 = "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b",
    )

    val ALL_ARTIFACTS: List<Artifact> = listOf(SEGMENTATION, EMBEDDING)

    val TOTAL_BYTES: Long = ALL_ARTIFACTS.sumOf { it.expectedBytes }

    /** Require ~60 MB usable space before starting download (~34 MB pack + safety margin). */
    const val REQUIRED_FREE_BYTES: Long = 60L * 1024L * 1024L
}
