package com.notcherry.lfm3pocket.voice

/**
 * Extensible voice session modes sharing a single [com.notcherry.lfm3pocket.dictation.ModelPackRegistry].
 * Today Hanami uses [SIMPLE_DICTATION] and [MEETING_DIARIZATION]; [HANDS_FREE_ASSISTANT] plugs into
 * the same pipeline without requiring a second model picker.
 */
enum class VoiceSessionMode(val wireName: String) {
    SIMPLE_DICTATION("simple_dictation"),
    MEETING_DIARIZATION("meeting_diarization"),
    HANDS_FREE_ASSISTANT("hands_free_assistant");

    companion object {
        fun fromWire(raw: String?): VoiceSessionMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: SIMPLE_DICTATION
    }
}

enum class ConfirmationChannel {
    VOICE_LEXICON,
    TOUCH,
}

enum class ActionRiskLevel {
    LOW,
    HIGH,
}

/**
 * User-controlled confirmation policy for proposed actions in voice mode.
 *
 * - Default (`allowVoiceConfirmForAllActions = false`): low-risk actions accept hands-free voice
 *   confirmation; high-risk actions require explicit screen/touch confirmation (ADR 0025).
 * - Opt-in (`allowVoiceConfirmForAllActions = true`): when the user explicitly enables hands-free
 *   voice confirmation in app options, **all** actions accept spoken confirmation regardless of risk.
 */
data class VoiceConfirmationPolicy(
    val allowVoiceConfirmForAllActions: Boolean = false,
) {
    fun requiredChannelFor(risk: ActionRiskLevel): ConfirmationChannel = when {
        allowVoiceConfirmForAllActions -> ConfirmationChannel.VOICE_LEXICON
        risk == ActionRiskLevel.LOW -> ConfirmationChannel.VOICE_LEXICON
        else -> ConfirmationChannel.TOUCH
    }
}

sealed interface TranscriptDestination {
    data class SaveNote(val sessionId: String) : TranscriptDestination
    data object SendToChatComposer : TranscriptDestination
    data class EvaluateIntentAndProposeAction(
        val policy: VoiceConfirmationPolicy,
    ) : TranscriptDestination
}
