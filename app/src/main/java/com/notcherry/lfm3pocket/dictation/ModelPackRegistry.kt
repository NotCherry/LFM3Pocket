package com.notcherry.lfm3pocket.dictation

import java.util.Locale

/**
 * Unified voice & speech capability registry shared by Dictation Studio and Chat voice settings.
 * Replaces scattered flat-boolean checks so every screen agrees on what each pack can do,
 * which languages it covers, and which pipeline slot is actually active.
 */
enum class ModelCapability {
    OFFLINE_ASR,
    LIVE_STREAMING_ASR,
    OFFLINE_DIARIZATION,
    LIVE_DIARIZATION,
    WORD_TIMESTAMPS,
    MULTILINGUAL_EU,
    ENGLISH_ONLY,
    CHAT_AUDIO_IN,
}

data class ModelPackDescriptor(
    val id: String,
    val displayName: String,
    val capabilities: Set<ModelCapability>,
    val approxSizeMb: Int,
    val minRamGb: Int,
    val isExperimental: Boolean = false,
    val requiresPackId: String? = null,
    val licenseLabel: String,
    val dictationChoice: DictationAsrChoice? = null,
) {
    fun supportsLanguage(languageTag: String?): Boolean {
        val lang = languageTag
            ?.trim()
            ?.replace('_', '-')
            ?.substringBefore('-')
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return if (ModelCapability.ENGLISH_ONLY in capabilities) {
            lang == "en"
        } else {
            true
        }
    }
}

object ModelPackRegistry {
    const val ID_NEMOTRON_LIVE_ASR = "nemotron_live_asr"
    const val ID_PARAKEET_V3 = "parakeet_v3"
    const val ID_DIAR_OFFLINE = "speaker_diarization"
    const val ID_DIAR_LIVE = "nemotron_live_diar"
    const val ID_TSTT_ACCURATE = "tstt_accurate"
    const val ID_TSTT_TINY = "tstt_tiny"
    const val ID_WHISTLE = "cactus_whistle"
    const val ID_OMNI_AUDIO = "omni_audio"

    val allPacks: List<ModelPackDescriptor> = listOf(
        ModelPackDescriptor(
            id = ID_NEMOTRON_LIVE_ASR,
            displayName = "Nemotron 3.5 Live Captions",
            capabilities = setOf(
                ModelCapability.LIVE_STREAMING_ASR,
                ModelCapability.OFFLINE_ASR,
                ModelCapability.WORD_TIMESTAMPS,
                ModelCapability.MULTILINGUAL_EU,
            ),
            approxSizeMb = 682,
            minRamGb = 5,
            licenseLabel = "NVIDIA OpenMDW-1.1 / Apache-2.0",
            dictationChoice = DictationAsrChoice.NEMOTRON_LIVE,
        ),
        ModelPackDescriptor(
            id = ID_PARAKEET_V3,
            displayName = "Parakeet TDT 0.6B v3",
            capabilities = setOf(
                ModelCapability.OFFLINE_ASR,
                ModelCapability.WORD_TIMESTAMPS,
                ModelCapability.MULTILINGUAL_EU,
            ),
            approxSizeMb = 671,
            minRamGb = 4,
            licenseLabel = "CC-BY-4.0 / Apache-2.0",
            dictationChoice = DictationAsrChoice.PARAKEET_V3,
        ),
        ModelPackDescriptor(
            id = ID_DIAR_OFFLINE,
            displayName = "Speaker Separation (Saved)",
            capabilities = setOf(ModelCapability.OFFLINE_DIARIZATION),
            approxSizeMb = 34,
            minRamGb = 3,
            licenseLabel = "MIT (pyannote) / Apache-2.0 (CAM++)",
        ),
        ModelPackDescriptor(
            id = ID_DIAR_LIVE,
            displayName = "Speaker Separation (Live Beta)",
            capabilities = setOf(ModelCapability.LIVE_DIARIZATION),
            approxSizeMb = 104,
            minRamGb = 5,
            isExperimental = true,
            requiresPackId = ID_NEMOTRON_LIVE_ASR,
            licenseLabel = "NVIDIA OpenMDW-1.1",
        ),
        ModelPackDescriptor(
            id = ID_TSTT_ACCURATE,
            displayName = "tstt Accurate (English)",
            capabilities = setOf(
                ModelCapability.OFFLINE_ASR,
                ModelCapability.ENGLISH_ONLY,
                ModelCapability.CHAT_AUDIO_IN,
            ),
            approxSizeMb = 117,
            minRamGb = 2,
            licenseLabel = "CC-BY-4.0 (NVIDIA NeMo)",
            dictationChoice = DictationAsrChoice.TSTT,
        ),
        ModelPackDescriptor(
            id = ID_TSTT_TINY,
            displayName = "tstt Tiny (English)",
            capabilities = setOf(
                ModelCapability.OFFLINE_ASR,
                ModelCapability.ENGLISH_ONLY,
                ModelCapability.CHAT_AUDIO_IN,
            ),
            approxSizeMb = 14,
            minRamGb = 2,
            licenseLabel = "CC-BY-4.0 (NVIDIA NeMo)",
            dictationChoice = DictationAsrChoice.TSTT,
        ),
        ModelPackDescriptor(
            id = ID_WHISTLE,
            displayName = "Cactus Whistle (English)",
            capabilities = setOf(
                ModelCapability.OFFLINE_ASR,
                ModelCapability.ENGLISH_ONLY,
                ModelCapability.CHAT_AUDIO_IN,
            ),
            approxSizeMb = 90,
            minRamGb = 2,
            licenseLabel = "Apache-2.0 (Cactus)",
            dictationChoice = DictationAsrChoice.WHISTLE,
        ),
        ModelPackDescriptor(
            id = ID_OMNI_AUDIO,
            displayName = "LFM3-Omni Audio In",
            capabilities = setOf(ModelCapability.CHAT_AUDIO_IN),
            approxSizeMb = 0,
            minRamGb = 4,
            licenseLabel = "Bundled with Omni model",
        ),
    )

    fun byId(id: String): ModelPackDescriptor? = allPacks.firstOrNull { it.id == id }

    fun chatCapablePacks(): List<ModelPackDescriptor> =
        allPacks.filter { ModelCapability.CHAT_AUDIO_IN in it.capabilities }

    fun isInstalled(packId: String, status: DictationAsrStatus): Boolean = when (packId) {
        ID_NEMOTRON_LIVE_ASR -> status.nemotronLiveAsrReady
        ID_PARAKEET_V3 -> status.parakeetV3Ready
        ID_DIAR_OFFLINE -> status.diarizationReady
        ID_DIAR_LIVE -> status.nemotronLiveDiarReady
        ID_TSTT_ACCURATE -> status.tsttAccurateReady
        ID_TSTT_TINY -> status.tsttTinyReady
        ID_WHISTLE -> status.whistleReady
        else -> false
    }

    /**
     * Returns an already-installed pack covering [languageTag] for Dictation if one exists,
     * so Nemotron-only users are never nagged to download another ~671 MB pack.
     */
    fun installedCoveringLanguage(languageTag: String?, status: DictationAsrStatus): ModelPackDescriptor? {
        val candidates = listOf(ID_PARAKEET_V3, ID_NEMOTRON_LIVE_ASR, ID_TSTT_ACCURATE, ID_TSTT_TINY, ID_WHISTLE)
        return candidates
            .mapNotNull { byId(it) }
            .firstOrNull { isInstalled(it.id, status) && it.supportsLanguage(languageTag) }
    }
}
