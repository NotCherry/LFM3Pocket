package com.notcherry.lfm3pocket

import java.util.Locale

/** Builds LFM3-Omni TTS chat prompts without depending on llama.cpp common templates. */
object SpeechPrompt {
    /** Prefer plain prose for Omni TTS; markdown markers often get spoken or confuse the voice model. */
    @JvmStatic
    fun spokenText(reply: String?): String {
        var text = ThinkingSanitizer.clean(reply).answer.trim { it <= ' ' }
        if (text.isEmpty()) return ""
        text = text.replace('\u00A0', ' ')
        text = text.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
        text = text.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
        text = text.replace(Regex("(?m)^\\s*\\d+\\.\\s+"), "")
        // Strip emphasis/code markers without deleting underscores inside tokens (e.g. FAKE_STREAM_BEGIN).
        text = text.replace("**", "").replace("`", "")
        text = text.replace(Regex("(?<!\\w)\\*([^*]+?)\\*(?!\\w)"), "$1")
        text = text.replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim { it <= ' ' }
        return text
    }

    @JvmStatic
    fun tts(text: String?, language: String?, voice: String?): String {
        if (text == null || text.trim { it <= ' ' }.isEmpty()) {
            throw IllegalArgumentException("text")
        }
        val lang = if (language == null || language.trim { it <= ' ' }.isEmpty()) {
            "en"
        } else {
            language.trim { it <= ' ' }
        }
        val spokenVoice = if (voice == null || voice.trim { it <= ' ' }.isEmpty()) {
            "female"
        } else {
            voice.trim { it <= ' ' }
        }
        // LFM3-Omni TTS chat template: empty think block then forced audio modality marker.
        // mtmd_helper_gen_audio requires the prompt to end on <|audio_start|>.
        return "<|startoftext|><|im_start|>system\n" +
            "Perform TTS in " + languageLabel(lang) + " using a " + spokenVoice + " voice." +
            "<|im_end|>\n<|im_start|>user\n" +
            text.trim { it <= ' ' } +
            "<|im_end|>\n<|im_start|>assistant\n" +
            "<think></think><|audio_start|>"
    }

    private fun languageLabel(language: String): String =
        when (language.lowercase(Locale.ROOT)) {
            "pl", "polish" -> "Polish"
            "en", "en-us", "en-gb", "english" -> "American English"
            else -> language
        }
}
