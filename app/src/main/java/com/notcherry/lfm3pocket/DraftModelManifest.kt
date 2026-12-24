package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Commit-pinned official Liquid AI `lfm3-drafters` GGUF presets for one-tap
 * speculative decoding downloads (DFlash2 and DSpark).
 */
object DraftModelManifest {
    enum class TargetFamily {
        LFM3_1_7B,
        LFM3_VL_2B,
    }

    @Suppress("LongParameterList")
    enum class Preset(
        val id: String,
        val displayName: String,
        val targetFamily: TargetFamily,
        val hfRepo: String,
        val hfRevision: String,
        val fileName: String,
        val expectedBytes: Long,
        val sha256: String,
    ) {
        LFM3_1_7B_DFLASH2_Q4_K_M(
            id = "lfm3-1.7b-dflash2-q4_k_m",
            displayName = "LFM3-1.7B · DFlash2 (Q4_K_M)",
            targetFamily = TargetFamily.LFM3_1_7B,
            hfRepo = "LiquidAI/LFM3-1.7B-DFlash2-GGUF",
            hfRevision = "d061c25fbbc1c516a1e0ff077e0195bf860d2277",
            fileName = "LFM3-1.7B-DFlash2-Q4_K_M.gguf",
            expectedBytes = 206_208_736L,
            sha256 = "1cc8d1243dbf03d7c3e11e29293f809db664dc3f54724a3561e2c30373569204",
        ),
        LFM3_1_7B_DSPARK_Q4_0(
            id = "lfm3-1.7b-dspark-q4_0",
            displayName = "LFM3-1.7B · DSpark (Q4_0)",
            targetFamily = TargetFamily.LFM3_1_7B,
            hfRepo = "LiquidAI/LFM3-1.7B-DSpark-GGUF",
            hfRevision = "b97c93b75ee67b3dc0d59aa81f30026581e99475",
            fileName = "LFM3-1.7B-DSpark-Q4_0.gguf",
            expectedBytes = 192_662_304L,
            sha256 = "808008c748bb4f50b29c455ea4320cab1de84a5bda283e0c16d3a415161a4710",
        ),
        LFM3_VL_2B_DFLASH2_Q4_K_M(
            id = "lfm3-vl-2b-dflash2-q4_k_m",
            displayName = "LFM3-VL-2B · DFlash2 (Q4_K_M)",
            targetFamily = TargetFamily.LFM3_VL_2B,
            hfRepo = "LiquidAI/LFM3-VL-2B-DFlash2-GGUF",
            hfRevision = "029d22bdaef815fd6ec44e9a6b01521b947a1729",
            fileName = "LFM3-VL-2B-DFlash2-Q4_K_M.gguf",
            expectedBytes = 206_208_800L,
            sha256 = "da5ad8f9a458a5efafe19354751ce9f98f58d01cc369c49ff43a3276311a0ec4",
        ),
        LFM3_VL_2B_DSPARK_Q4_0(
            id = "lfm3-vl-2b-dspark-q4_0",
            displayName = "LFM3-VL-2B · DSpark (Q4_0)",
            targetFamily = TargetFamily.LFM3_VL_2B,
            hfRepo = "LiquidAI/LFM3-VL-2B-DSpark-GGUF",
            hfRevision = "72de8b7c68c5d25a7e08ec09ffaf38033d5f8575",
            fileName = "LFM3-VL-2B-DSpark-Q4_0.gguf",
            expectedBytes = 192_662_336L,
            sha256 = "191b6f39f08c90dbc8e016cbcf155c2338ba7fe6444968fb1ae7e2d024ab96fc",
        ),
        ;

        fun resolveUrl(): String = "https://huggingface.co/$hfRepo/resolve/$hfRevision/$fileName"
    }

    fun fromId(id: String?): Preset? {
        val trimmed = id?.trim()
        if (trimmed.isNullOrEmpty()) return null
        return Preset.entries.firstOrNull { preset ->
            preset.id.equals(trimmed, ignoreCase = true) ||
                preset.name.equals(trimmed, ignoreCase = true)
        }
    }

    fun fromIdOrDefault(id: String?): Preset = fromId(id) ?: Preset.LFM3_1_7B_DFLASH2_Q4_K_M

    fun recommendForLoadedModel(modelName: String?, hasVisionProjector: Boolean): Preset {
        val normalized = modelName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isVision = hasVisionProjector ||
            normalized.contains("vl") ||
            normalized.contains("vision")
        return if (isVision) {
            Preset.LFM3_VL_2B_DFLASH2_Q4_K_M
        } else {
            Preset.LFM3_1_7B_DFLASH2_Q4_K_M
        }
    }
}
