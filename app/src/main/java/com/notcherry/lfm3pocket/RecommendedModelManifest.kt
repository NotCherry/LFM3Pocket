package com.notcherry.lfm3pocket

/** One pinned file inside a recommended LFM3 model download pack. */
data class ModelPackFile(
    val fileName: String,
    val url: String,
    val expectedSha256: String,
    val sizeBytes: Long,
    val isProjector: Boolean = false,
)

/** Curated, auto-selected Liquid AI LFM3 variant for one-tap onboarding download. */
data class RecommendedModelVariant(
    val id: String,
    val displayName: String,
    val isOmni: Boolean,
    val minRecommendedRamMb: Long,
    val minTightRamMb: Long,
    val files: List<ModelPackFile>,
    val licenseName: String = RecommendedModelManifest.LICENSE_NAME,
) {
    val totalBytes: Long
        get() = files.sumOf { it.sizeBytes }

    val modelFile: ModelPackFile
        get() = files.first { !it.isProjector }

    val projectorFile: ModelPackFile?
        get() = files.firstOrNull { it.isProjector }
}

/**
 * Pinned Hugging Face revisions, exact byte sizes, and SHA-256 digests for
 * official Liquid AI LFM3 / LFM3-Omni GGUF packs (LFM Open License v1.0).
 *
 * Weights are never bundled inside the APK; they are downloaded directly by the
 * user from Hugging Face when tapping "Download recommended model".
 */
object RecommendedModelManifest {
    const val LICENSE_NAME: String = "LFM Open License v1.0"
    const val STORAGE_HEADROOM_BYTES: Long = 512L * 1024L * 1024L

    const val TEXT_HF_REPO: String = "LiquidAI/LFM3-1.7B-GGUF"
    const val TEXT_HF_REVISION: String = "cd0c74c575b5c416f3011b5b4c298077f26ca8c2"

    const val OMNI_HF_REPO: String = "LiquidAI/LFM3-Omni-2B-GGUF"
    const val OMNI_HF_REVISION: String = "d508b88f08a5b4286f2d2805a6a8d69a0ff44c72"

    private const val TEXT_BASE: String =
        "https://huggingface.co/$TEXT_HF_REPO/resolve/$TEXT_HF_REVISION/"
    private const val OMNI_BASE: String =
        "https://huggingface.co/$OMNI_HF_REPO/resolve/$OMNI_HF_REVISION/"

    const val ID_TEXT_QAD_Q4_0: String = "lfm3-1.7b-qad-q4_0"
    const val ID_OMNI_Q4_K_M: String = "lfm3-omni-2b-q4_k_m"
    const val ID_OMNI_Q8_0: String = "lfm3-omni-2b-q8_0"

    /**
     * Compact quantization-aware distilled text model (~1.05 GB).
     * Used as the smaller fallback on 4 GB devices (with tight-RAM warning) or
     * when storage cannot hold LFM3-Omni.
     */
    val TEXT_QAD_Q4_0: RecommendedModelVariant = RecommendedModelVariant(
        id = ID_TEXT_QAD_Q4_0,
        displayName = "LFM3 1.7B (QAD-Q4_0)",
        isOmni = false,
        minRecommendedRamMb = 5_000L,
        minTightRamMb = 3_400L,
        files = listOf(
            ModelPackFile(
                fileName = "LFM3-1.7B-QAD-Q4_0.gguf",
                url = "${TEXT_BASE}LFM3-1.7B-QAD-Q4_0.gguf",
                expectedSha256 = "43a7d09a0e9cba91b63eb7052488b9564569bddfd65754d2e426465e572a7452",
                sizeBytes = 1_049_615_680L,
            ),
        ),
    )

    /**
     * Default multimodal (text, vision, audio) pack (~1.39 GB total) for 6–8 GB devices.
     * Matches the verified revision and digests in `docs/OMNI_EMULATOR_RESULTS.md`.
     */
    val OMNI_Q4_K_M: RecommendedModelVariant = RecommendedModelVariant(
        id = ID_OMNI_Q4_K_M,
        displayName = "LFM3-Omni 2B (Q4_K_M)",
        isOmni = true,
        minRecommendedRamMb = 5_000L,
        minTightRamMb = 5_000L,
        files = listOf(
            ModelPackFile(
                fileName = "LFM3-Omni-2B-Q4_K_M.gguf",
                url = "${OMNI_BASE}LFM3-Omni-2B-Q4_K_M.gguf",
                expectedSha256 = "9f8d30e9d4fd7a9349d586e077988229b3ca0a0e4ad730897563d1eccc9893e2",
                sizeBytes = 1_099_630_080L,
            ),
            ModelPackFile(
                fileName = "mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
                url = "${OMNI_BASE}mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
                expectedSha256 = "0a746c0794782a16d4456b230c2a0b5888a2d94a6677211edbed7d7a4177a39a",
                sizeBytes = 291_586_720L,
                isProjector = true,
            ),
        ),
    )

    /** Higher-precision multimodal pack (~2.35 GB total) for 12+ GB devices. */
    val OMNI_Q8_0: RecommendedModelVariant = RecommendedModelVariant(
        id = ID_OMNI_Q8_0,
        displayName = "LFM3-Omni 2B (Q8_0)",
        isOmni = true,
        minRecommendedRamMb = 10_240L,
        minTightRamMb = 10_240L,
        files = listOf(
            ModelPackFile(
                fileName = "LFM3-Omni-2B-Q8_0.gguf",
                url = "${OMNI_BASE}LFM3-Omni-2B-Q8_0.gguf",
                expectedSha256 = "59118f661eaacb93d204723d76355b53347f0940b508c11412f6290fd49158d4",
                sizeBytes = 1_846_240_768L,
            ),
            ModelPackFile(
                fileName = "mmproj-LFM3-Omni-2B-Q8_0.gguf",
                url = "${OMNI_BASE}mmproj-LFM3-Omni-2B-Q8_0.gguf",
                expectedSha256 = "8a25f9d1931244429de404fccacfb7fb933970a36aa5688d2f5069f29c6b27b1",
                sizeBytes = 506_842_528L,
                isProjector = true,
            ),
        ),
    )

    /** Ordered from highest capability/quality to smallest fallback. */
    val ALL_BY_PREFERENCE: List<RecommendedModelVariant> = listOf(
        OMNI_Q8_0,
        OMNI_Q4_K_M,
        TEXT_QAD_Q4_0,
    )

    fun byId(id: String?): RecommendedModelVariant? =
        ALL_BY_PREFERENCE.firstOrNull { it.id == id }
}
