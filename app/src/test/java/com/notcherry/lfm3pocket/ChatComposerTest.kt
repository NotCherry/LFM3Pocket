package com.notcherry.lfm3pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch 2 contract: Send is quiet until there is something to send. */
class ChatComposerTest {
    private fun state(
        input: String = "",
        hostCanSend: Boolean = true,
        hasPendingAttachment: Boolean = false,
    ) = ChatComposerState(
        input = input,
        hostCanSend = hostCanSend,
        hasPendingAttachment = hasPendingAttachment,
    )

    @Test
    fun emptyOrBlankInputKeepsSendQuiet() {
        assertFalse(chatComposerSendEnabled(state()))
        assertFalse(chatComposerSendEnabled(state(input = "   \n")))
    }

    @Test
    fun textEnablesSendOnlyWhenHostIsReady() {
        assertTrue(chatComposerSendEnabled(state(input = "Cześć")))
        assertFalse(chatComposerSendEnabled(state(input = "Cześć", hostCanSend = false)))
    }

    @Test
    fun stopReplacesSendSoButtonCountStaysStable() {
        assertTrue(chatComposerShowsSend(state()))
        assertFalse(
            chatComposerShowsSend(
                ChatComposerState(input = "x", hostCanSend = false, showStop = true),
            ),
        )
    }

    @Test
    fun pendingAttachmentAloneStillSends() {
        // The session accepts an attachment-only turn; the pill must not
        // strand a photo/document/voice note behind a disabled Send.
        assertTrue(chatComposerSendEnabled(state(hasPendingAttachment = true)))
        assertFalse(
            chatComposerSendEnabled(state(hostCanSend = false, hasPendingAttachment = true)),
        )
    }
}
