package com.notcherry.lfm3pocket

import java.util.Collections
import java.util.Objects

/**
 * Immutable structured chat snapshot for Atlas UI (U05).
 * Flat automator text is derived via [FlatTranscript] → [FlatTranscriptFormatter].
 */
class ChatSnapshot(
    turns: List<Turn>?,
    status: String?,
    @JvmField val generating: Boolean,
    activeDocumentNames: List<String>?,
    traceLines: List<String>?,
    activeDocuments: List<AttachmentRef>?,
    activeImages: List<AttachmentRef>?,
) {
    class Source(
        title: String?,
        url: String?,
        snippet: String?,
    ) {
        @JvmField val title: String = title ?: ""

        @JvmField val url: String = url ?: ""

        @JvmField val snippet: String = snippet ?: ""
    }

    /** Clickable attachment metadata carried from ChatSession into ChatTurnList / ChatPanel. */
    class AttachmentRef(
        kind: String?,
        label: String?,
        path: String?,
        sourceUri: String?,
        fallbackText: String?,
    ) {
        @JvmField val kind: String = kind ?: "OTHER"

        @JvmField val label: String = label ?: ""

        @JvmField val path: String = path ?: ""

        @JvmField val sourceUri: String = sourceUri ?: ""

        @JvmField val fallbackText: String = fallbackText ?: ""
    }

    /**
     * Structured tool-call record rendered as an expandable Antigravity-style step in live chat
     * and restored conversations.
     */
    @Suppress("LongParameterList") // Preserves existing Java constructor signature.
    class ToolCall(
        id: String?,
        toolName: String?,
        title: String?,
        summary: String?,
        argumentsJson: String?,
        status: String?,
        resultText: String?,
        @JvmField val running: Boolean,
        @JvmField val pending: Boolean,
        @JvmField val succeeded: Boolean,
        durationMs: Long,
    ) {
        @JvmField val id: String = id ?: ""

        @JvmField val toolName: String = toolName ?: ""

        @JvmField val title: String = title ?: ""

        @JvmField val summary: String = summary ?: ""

        @JvmField val argumentsJson: String = argumentsJson ?: "{}"

        @JvmField val status: String = status ?: ""

        @JvmField val resultText: String = resultText ?: ""

        @JvmField val durationMs: Long = maxOf(0L, durationMs)
    }

    /**
     * One visible turn. [role] is `"user"` or `"assistant"`.
     * [reasoning] is optional cleaned think-block text for the Reasoning rail (never in answer body).
     */
    @Suppress("LongParameterList") // Preserves existing Java constructor signatures.
    class Turn(
        role: String?,
        text: String?,
        reasoning: String?,
        sources: List<Source>?,
        @JvmField val streaming: Boolean,
        /** True when this assistant reply was cut off by process death. */
        @JvmField val interrupted: Boolean,
        turnId: String?,
        attachments: List<AttachmentRef>?,
        toolCalls: List<ToolCall>?,
    ) {
        @JvmField val role: String = Objects.requireNonNull(role, "role") as String

        @JvmField val text: String = text ?: ""

        @JvmField val reasoning: String? = if (reasoning.isNullOrEmpty()) null else reasoning

        @JvmField val sources: List<Source> =
            Collections.unmodifiableList(if (sources == null) emptyList() else ArrayList(sources))

        /** Persistence id for interrupted retries; null otherwise. */
        @JvmField val turnId: String? = if (turnId.isNullOrEmpty()) null else turnId

        /** Clickable attachment references for this turn (photos, PDF pages, documents, voice). */
        @JvmField val attachments: List<AttachmentRef> =
            if (attachments.isNullOrEmpty()) {
                emptyList()
            } else {
                Collections.unmodifiableList(ArrayList(attachments))
            }

        /** Expandable tool calls executed or proposed during this assistant turn. */
        @JvmField val toolCalls: List<ToolCall> =
            if (toolCalls.isNullOrEmpty()) {
                emptyList()
            } else {
                Collections.unmodifiableList(ArrayList(toolCalls))
            }

        constructor(
            role: String?,
            text: String?,
            reasoning: String?,
            sources: List<Source>?,
            streaming: Boolean,
        ) : this(role, text, reasoning, sources, streaming, false, null, emptyList(), emptyList())

        constructor(
            role: String?,
            text: String?,
            reasoning: String?,
            sources: List<Source>?,
            streaming: Boolean,
            interrupted: Boolean,
            turnId: String?,
        ) : this(role, text, reasoning, sources, streaming, interrupted, turnId, emptyList(), emptyList())

        constructor(
            role: String?,
            text: String?,
            reasoning: String?,
            sources: List<Source>?,
            streaming: Boolean,
            interrupted: Boolean,
            turnId: String?,
            attachments: List<AttachmentRef>?,
        ) : this(role, text, reasoning, sources, streaming, interrupted, turnId, attachments, emptyList())
    }

    @JvmField val turns: List<Turn> =
        Collections.unmodifiableList(if (turns == null) emptyList() else ArrayList(turns))

    @JvmField val status: String = status ?: ""

    @JvmField val activeDocumentNames: List<String> =
        if (activeDocumentNames == null) {
            emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(activeDocumentNames))
        }

    @JvmField val traceLines: List<String> =
        if (traceLines == null) {
            emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(traceLines))
        }

    @JvmField val activeDocuments: List<AttachmentRef> =
        if (activeDocuments.isNullOrEmpty()) {
            emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(activeDocuments))
        }

    @JvmField val activeImages: List<AttachmentRef> =
        if (activeImages.isNullOrEmpty()) {
            emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(activeImages))
        }

    constructor(
        turns: List<Turn>?,
        status: String?,
        generating: Boolean,
    ) : this(turns, status, generating, emptyList(), emptyList(), emptyList(), emptyList())

    constructor(
        turns: List<Turn>?,
        status: String?,
        generating: Boolean,
        activeDocumentNames: List<String>?,
        traceLines: List<String>?,
    ) : this(turns, status, generating, activeDocumentNames, traceLines, emptyList(), emptyList())
}
