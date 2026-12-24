package com.notcherry.lfm3pocket.voice

import com.notcherry.lfm3pocket.VoiceConfirmLexicon

/**
 * Pure routing seam bridging a finalized dictation transcript into either a note, the chat
 * composer, or a future hands-free action confirmation flow. Delegates spoken yes/no
 * classification to [VoiceConfirmLexicon] as the single source of truth (fail-closed on conflict).
 */
object HandsFreeActionRouter {

    enum class ConfirmationDecision {
        CONFIRM,
        CANCEL,
        UNRECOGNIZED,
    }

    fun destinationFor(
        mode: VoiceSessionMode,
        sessionId: String,
        policy: VoiceConfirmationPolicy = VoiceConfirmationPolicy(),
    ): TranscriptDestination = when (mode) {
        VoiceSessionMode.SIMPLE_DICTATION -> TranscriptDestination.SendToChatComposer
        VoiceSessionMode.MEETING_DIARIZATION -> TranscriptDestination.SaveNote(sessionId)
        VoiceSessionMode.HANDS_FREE_ASSISTANT -> TranscriptDestination.EvaluateIntentAndProposeAction(policy)
    }

    fun classifySpokenReply(utterance: String?): ConfirmationDecision =
        when (VoiceConfirmLexicon.matchTranscript(utterance)) {
            VoiceConfirmLexicon.Decision.APPROVE -> ConfirmationDecision.CONFIRM
            VoiceConfirmLexicon.Decision.REJECT -> ConfirmationDecision.CANCEL
            VoiceConfirmLexicon.Decision.AMBIGUOUS -> ConfirmationDecision.UNRECOGNIZED
        }

    fun canExecuteWithVoice(
        policy: VoiceConfirmationPolicy,
        risk: ActionRiskLevel,
        utterance: String?,
    ): Boolean =
        policy.requiredChannelFor(risk) == ConfirmationChannel.VOICE_LEXICON &&
            classifySpokenReply(utterance) == ConfirmationDecision.CONFIRM
}
