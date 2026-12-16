package com.notcherry.lfm3pocket

import java.time.ZonedDateTime
import java.util.Locale

/** LFM3-native tool card for voice-action turns (XML tool call or concise spoken reply). */
object VoiceToolPromptCard {
    @JvmStatic
    fun onePassAudioPrompt(locale: Locale?): String =
        onePassAudioPrompt(locale, LfmToolCatalog.Capabilities.offlineDefaults())

    @JvmStatic
    @JvmOverloads
    fun onePassAudioPrompt(
        locale: Locale?,
        capabilities: LfmToolCatalog.Capabilities?,
        replyDirective: String? = null,
    ): String =
        "<|startoftext|><|im_start|>system\n" +
            LfmToolCatalog.voiceOnePassSystemPrompt(capabilities, locale, replyDirective) + "\n" +
            "<|im_end|>\n" +
            "<|im_start|>user\n" +
            LfmToolCatalog.turnContextLine(ZonedDateTime.now(), capabilities) + "\n" +
            "Listen to the attached audio. Answer the user or emit a <tool_call>.\n" +
            "<__media__><|im_end|>\n" +
            "<|im_start|>assistant\n"

    /** Text-only voice-action prompt for STT-transcribed input (no media attachment). */
    @JvmStatic
    fun onePassTextPrompt(locale: Locale?, userText: String?): String =
        onePassTextPrompt(locale, userText, LfmToolCatalog.Capabilities.offlineDefaults())

    @JvmStatic
    @JvmOverloads
    fun onePassTextPrompt(
        locale: Locale?,
        userText: String?,
        capabilities: LfmToolCatalog.Capabilities?,
        replyDirective: String? = null,
    ): String {
        val safeText = userText?.trim { it <= ' ' } ?: ""
        return "<|startoftext|><|im_start|>system\n" +
            LfmToolCatalog.voiceOnePassSystemPrompt(capabilities, locale, replyDirective) + "\n" +
            "<|im_end|>\n" +
            "<|im_start|>user\n" +
            LfmToolCatalog.turnContextLine(ZonedDateTime.now(), capabilities) + "\n" +
            safeText + "<|im_end|>\n" +
            "<|im_start|>assistant\n"
    }

    /** Transcript-only confirm listen (Omni ASR pass on a short clip). */
    @JvmStatic
    fun confirmAsrPrompt(): String =
        "<|startoftext|><|im_start|>system\nPerform ASR.\n<|im_end|>\n" +
            "<|im_start|>user\n<__media__><|im_end|>\n" +
            "<|im_start|>assistant\n"

    @JvmStatic
    fun containsToolNames(prompt: String?): Boolean =
        prompt != null && prompt.contains("set_timer") && prompt.contains("toggle_flashlight")
}
