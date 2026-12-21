@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Ledger storage for quality-OCR results (spec section 4.5): one OBS entry
 * of kind [SceneLedger.OCR_QUALITY_KIND] with the lines in reading order,
 * engine + model pin, and mean confidence. The frame itself stays RAM-only
 * (`frameRef` null, unpinned, TTL expiry) unless a later pin flow stores it.
 *
 * `extractedTextJson` is an object `{engine, modelPin, language, lines:[…]}`
 * for this kind; Mirage entries keep the bare line array. The prompt slice
 * parses both shapes, and the verbatim lines it renders stay untrusted-
 * labelled there. No Room schema change: kind is already a free string
 * column validated against [SceneLedger.KINDS].
 */
object PaddleOcrLedger {
    /** First lines joined, capped to the shared summary token budget. */
    fun summaryFor(lines: List<PaddleOcrLine>): String {
        var summary = PaddleOcrLine.sanitize(lines)
            .take(3)
            .joinToString("; ") { it.text }
        while (summary.isNotEmpty() &&
            SceneLedger.tokenEstimate(summary) > SceneLedger.MAX_SUMMARY_TOKENS
        ) {
            val cut = summary.lastIndexOf(' ')
            if (cut <= 0) break
            summary = summary.substring(0, cut)
        }
        return summary
    }

    /** Mean recogniser confidence; 0 when no line reports one. */
    fun confidenceFor(lines: List<PaddleOcrLine>): Double {
        val scores = lines.mapNotNull { it.confidence }
        if (scores.isEmpty()) return 0.0
        return (scores.sum() / scores.size).coerceIn(0.0, 1.0)
    }

    fun extractedTextJson(
        lines: List<PaddleOcrLine>,
        engine: String,
        modelPin: String,
        languageTag: String,
    ): String = buildJsonObject {
        put("engine", JsonPrimitive(engine))
        put("modelPin", JsonPrimitive(modelPin))
        put("language", JsonPrimitive(languageTag))
        putJsonArray("lines") {
            for (line in PaddleOcrLine.sanitize(lines)) add(lineJson(line))
        }
    }.toString()

    private fun lineJson(line: PaddleOcrLine) = buildJsonObject {
        put("text", JsonPrimitive(line.text))
        line.confidence?.let { put("score", JsonPrimitive(it)) }
        line.bounds()?.let { box ->
            putJsonArray("box") {
                add(JsonPrimitive(box.left))
                add(JsonPrimitive(box.top))
                add(JsonPrimitive(box.right))
                add(JsonPrimitive(box.bottom))
            }
        }
        if (line.polygon.isNotEmpty()) {
            putJsonArray("polygon") {
                for (point in line.polygon) {
                    add(JsonArray(listOf(JsonPrimitive(point.x), JsonPrimitive(point.y))))
                }
            }
        }
        if (line.isLowConfidence) put("lowConfidence", JsonPrimitive(true))
    }
}

sealed class OcrLedgerAppendResult {
    data class Inserted(val observation: SceneObservation) : OcrLedgerAppendResult()
    data class Duplicate(val existingSeq: Long) : OcrLedgerAppendResult()

    /** ID/payment content or empty OCR: nothing was stored, by design. */
    data class Refused(val reason: String) : OcrLedgerAppendResult()
}

/**
 * Append path for quality-OCR entries. Dedupe runs only against earlier
 * `ocr_quality` entries: a quality read of the same text Mirage already
 * logged roughly must still land, because it supersedes the rough read.
 */
class PaddleOcrLedgerRepository(private val dao: SceneLedgerDao) {
    @Suppress("LongParameterList") // One observation's worth of fields, mirrors the entity.
    @Synchronized
    fun append(
        conversationId: String,
        sessionId: String,
        lines: List<PaddleOcrLine>,
        engine: String,
        modelPin: String,
        languageTag: String,
        contentKind: PaddleOcrContentKind,
        frameHash: Long,
        nowMs: Long,
        ttlMs: Long = SceneLedger.DEFAULT_TTL_MS,
    ): OcrLedgerAppendResult {
        if (contentKind.storageRefused) {
            return OcrLedgerAppendResult.Refused(
                "sensitive content is never stored in the ledger",
            )
        }
        val ordered = PaddleOcrReadingOrder.order(lines)
        if (ordered.isEmpty()) {
            return OcrLedgerAppendResult.Refused("no OCR lines to store")
        }
        dao.pruneExpired(conversationId, nowMs)
        val summary = PaddleOcrLedger.summaryFor(ordered)
        val textJson = PaddleOcrLedger.extractedTextJson(ordered, engine, modelPin, languageTag)
        val duplicate = dao.recentLive(conversationId, nowMs, SceneLedgerRepository.RECENT_LIMIT)
            .filter { it.kind == SceneLedger.OCR_QUALITY_KIND }
            .firstOrNull { SceneLedger.isDuplicate(it, frameHash, textJson, summary) }
        if (duplicate != null) return OcrLedgerAppendResult.Duplicate(duplicate.seq)
        val seq = (dao.lastSeq(conversationId) ?: 0L) + 1L
        val observation = SceneObservation(
            id = "$conversationId/OBS-$seq",
            conversationId = conversationId,
            sessionId = sessionId,
            seq = seq,
            createdAt = nowMs,
            kind = SceneLedger.OCR_QUALITY_KIND,
            summary = summary,
            extractedTextJson = textJson,
            confidence = PaddleOcrLedger.confidenceFor(ordered),
            frameHash = frameHash,
            frameRef = null,
            pinned = false,
            expiresAt = nowMs + ttlMs,
        )
        dao.insertObservation(observation)
        return OcrLedgerAppendResult.Inserted(observation)
    }
}
