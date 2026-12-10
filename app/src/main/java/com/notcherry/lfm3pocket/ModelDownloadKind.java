package com.notcherry.lfm3pocket;

/** Identifies a managed large-model download job shown in Settings. */
public enum ModelDownloadKind {
    CACTUS_WHISTLE,
    TINY_VOCA,
    TSTT,
    PARAKEET_V3,
    SPEAKER_DIARIZATION,
    NEMOTRON_STREAMING_ASR,
    NEMOTRON_STREAMING_DIAR;

    public String workUniqueName() {
        return "model_download_" + name().toLowerCase(java.util.Locale.ROOT);
    }

    public int notificationId() {
        return 40_000 + ordinal();
    }
}