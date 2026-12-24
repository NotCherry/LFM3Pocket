package com.notcherry.lfm3pocket

import java.util.Locale

/** Identifies a managed large-model download job shown in Settings. */
enum class ModelDownloadKind {
    CACTUS_WHISTLE,
    TINY_VOCA,
    TSTT,
    PARAKEET_V3,
    SPEAKER_DIARIZATION,
    NEMOTRON_STREAMING_ASR,
    NEMOTRON_STREAMING_DIAR,
    RECOMMENDED_LFM3,
    MIRAGE,
    DRAFT_MODEL,
    ;

    fun workUniqueName(): String = "model_download_" + name.lowercase(Locale.ROOT)

    fun notificationId(): Int = 40_000 + ordinal
}
