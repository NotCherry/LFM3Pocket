package com.notcherry.lfm3pocket

import java.util.Collections

/** Draft and send message actions (intent-based; no silent send). */
class MessageActionController(drafts: MessageDraftStore?, actions: AndroidMessageActions?) {
    private val drafts: MessageDraftStore
    private val actions: AndroidMessageActions

    init {
        require(drafts != null && actions != null) { "Missing dependencies" }
        this.drafts = drafts
        this.actions = actions
    }

    fun draftMessage(
        channel: String?,
        to: String?,
        body: String?,
        sharePackage: String?,
    ): AndroidActionExecutor.ActionResult =
        when (channel) {
            null -> fail("INVALID_ARGUMENTS", "Missing channel")
            "sms" -> {
                val d = drafts.create("sms", to ?: "", body, null)
                ok("DRAFT_CREATED", "Draft created (id=${d.id}). Approve to open SMS composer.")
            }
            "share" -> if (sharePackage == null || !isAllowedSharePackage(sharePackage)) {
                fail("INVALID_ARGUMENTS", "Share package is not allowlisted.")
            } else {
                val d = drafts.create("share", to ?: "", body, sharePackage)
                ok(
                    "DRAFT_CREATED",
                    "Draft created (id=${d.id}). Approve to open composer in the selected app.",
                )
            }
            else -> fail("INVALID_ARGUMENTS", "Unsupported channel")
        }

    @Suppress("TooGenericExceptionCaught")
    fun sendMessage(draftId: String?): AndroidActionExecutor.ActionResult {
        val draft = if (draftId.isNullOrEmpty()) null else drafts.get(draftId)
        return when {
            draftId.isNullOrEmpty() -> fail("INVALID_ARGUMENTS", "Missing draft_id")
            draft == null -> fail("DRAFT_NOT_FOUND", "Draft not found or expired. Create a draft first.")
            else -> openComposer(draft)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun openComposer(d: MessageDraftStore.Draft): AndroidActionExecutor.ActionResult =
        try {
            when (d.channel) {
                "sms" -> {
                    actions.openSmsComposer(d.to, d.body)
                    ok("SMS_COMPOSER_OPENED", "Opened SMS composer. Nothing was sent automatically.")
                }
                "share" -> {
                    actions.openShareToPackage(d.sharePackage, d.body)
                    ok(
                        "SHARE_COMPOSER_OPENED",
                        "Opened composer in the selected app. Nothing was sent automatically.",
                    )
                }
                else -> fail("INVALID_ARGUMENTS", "Unknown draft channel")
            }
        } catch (e: Exception) {
            fail("COMPOSER_FAILED", e.message ?: "Could not open composer")
        }

    companion object {
        @JvmField
        val ALLOWED_SHARE_PACKAGES: Set<String> = Collections.unmodifiableSet(
            linkedSetOf(
                "com.whatsapp",
                "org.telegram.messenger",
                "org.thoughtcrime.securesms",
            ),
        )

        @JvmStatic
        fun isAllowedSharePackage(pkg: String?): Boolean =
            pkg != null && ALLOWED_SHARE_PACKAGES.contains(pkg)

        private fun ok(status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(true, status, message)

        private fun fail(status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(false, status, message)
    }
}
