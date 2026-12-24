package com.notcherry.lfm3pocket.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VoiceSessionModeTest {

    @Test
    fun `default policy requires touch for high risk and allows voice for low risk`() {
        val policy = VoiceConfirmationPolicy()
        assertFalse(policy.allowVoiceConfirmForAllActions)
        assertEquals(ConfirmationChannel.VOICE_LEXICON, policy.requiredChannelFor(ActionRiskLevel.LOW))
        assertEquals(ConfirmationChannel.TOUCH, policy.requiredChannelFor(ActionRiskLevel.HIGH))
        assertTrue(HandsFreeActionRouter.canExecuteWithVoice(policy, ActionRiskLevel.LOW, "Yes, do it"))
        assertFalse(HandsFreeActionRouter.canExecuteWithVoice(policy, ActionRiskLevel.HIGH, "yes"))
    }

    @Test
    fun `opt in hands free policy allows spoken confirmation for all actions regardless of risk`() {
        val policy = VoiceConfirmationPolicy(allowVoiceConfirmForAllActions = true)
        assertEquals(ConfirmationChannel.VOICE_LEXICON, policy.requiredChannelFor(ActionRiskLevel.LOW))
        assertEquals(ConfirmationChannel.VOICE_LEXICON, policy.requiredChannelFor(ActionRiskLevel.HIGH))
        assertTrue(HandsFreeActionRouter.canExecuteWithVoice(policy, ActionRiskLevel.HIGH, "Do it!"))
        assertTrue(HandsFreeActionRouter.canExecuteWithVoice(policy, ActionRiskLevel.HIGH, "tak"))
        assertFalse(HandsFreeActionRouter.canExecuteWithVoice(policy, ActionRiskLevel.HIGH, "cancel"))
    }

    @Test
    fun `router maps voice session modes and parses wire names cleanly`() {
        val policy = VoiceConfirmationPolicy(allowVoiceConfirmForAllActions = true)
        assertEquals(
            TranscriptDestination.SendToChatComposer,
            HandsFreeActionRouter.destinationFor(VoiceSessionMode.SIMPLE_DICTATION, "s1", policy),
        )
        assertEquals(
            TranscriptDestination.SaveNote("s1"),
            HandsFreeActionRouter.destinationFor(VoiceSessionMode.MEETING_DIARIZATION, "s1", policy),
        )
        assertEquals(
            TranscriptDestination.EvaluateIntentAndProposeAction(policy),
            HandsFreeActionRouter.destinationFor(VoiceSessionMode.HANDS_FREE_ASSISTANT, "s1", policy),
        )
        assertEquals(VoiceSessionMode.HANDS_FREE_ASSISTANT, VoiceSessionMode.fromWire(" HANDS_FREE_ASSISTANT "))
        assertEquals(VoiceSessionMode.SIMPLE_DICTATION, VoiceSessionMode.fromWire(null))
        assertEquals(VoiceSessionMode.SIMPLE_DICTATION, VoiceSessionMode.fromWire("unknown"))
    }

    @Test
    fun `spoken reply classifier handles punctuation conflicts null and turkish locale`() {
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.CONFIRM,
            HandsFreeActionRouter.classifySpokenReply("  Potwierdzam! "),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.CONFIRM,
            HandsFreeActionRouter.classifySpokenReply("yes,do it"),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.CANCEL,
            HandsFreeActionRouter.classifySpokenReply("Anuluj."),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.UNRECOGNIZED,
            HandsFreeActionRouter.classifySpokenReply("tak nie"),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.UNRECOGNIZED,
            HandsFreeActionRouter.classifySpokenReply("yes cancel"),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.UNRECOGNIZED,
            HandsFreeActionRouter.classifySpokenReply(null),
        )
        assertEquals(
            HandsFreeActionRouter.ConfirmationDecision.UNRECOGNIZED,
            HandsFreeActionRouter.classifySpokenReply("  ... "),
        )

        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(
                HandsFreeActionRouter.ConfirmationDecision.CONFIRM,
                HandsFreeActionRouter.classifySpokenReply("DO IT"),
            )
            assertEquals(
                HandsFreeActionRouter.ConfirmationDecision.CANCEL,
                HandsFreeActionRouter.classifySpokenReply("NIE"),
            )
        } finally {
            Locale.setDefault(prev)
        }
    }
}
