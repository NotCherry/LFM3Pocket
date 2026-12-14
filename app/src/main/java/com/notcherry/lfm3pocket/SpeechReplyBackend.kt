package com.notcherry.lfm3pocket

/** Chooses how assistant replies are spoken (Omni, tiny-voca, or system TTS). */
enum class SpeechReplyBackend {
    /** LFM3-Omni local mtmd speech generation (existing default). */
    OMNI,

    /** English-only optional tiny-voca ONNX path. */
    TINY_VOCA,

    /** Android [android.speech.tts.TextToSpeech] fallback. */
    SYSTEM_TTS,
}
