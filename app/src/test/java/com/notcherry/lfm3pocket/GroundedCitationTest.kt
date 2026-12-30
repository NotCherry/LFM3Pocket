package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grounded citations: verification, gate decisions, relevance, headings. */
class GroundedCitationTest {
    private val note = SourceFragment(
        CitationSource.Note("notes/trip.md", "Budget"),
        "# Trip\n## Budget\nThe train to Gdańsk costs 189 zł and leaves at 06:12.\n" +
            "Hotel *breakfast* is included in the price.",
    )
    private val pdf = SourceFragment(
        CitationSource.Pdf("contract.pdf", 3),
        "The notice period is three months from the end of the calendar quarter.",
    )

    @Test
    fun verbatimQuoteVerifiesDespiteCaseWhitespaceAndMarkdown() {
        assertTrue(
            GroundedCitations.quoteVerifies(
                "the  train to Gdańsk\ncosts 189 zł",
                note.text,
            ),
        )
        assertTrue(GroundedCitations.quoteVerifies("Hotel breakfast is included", note.text))
    }

    @Test
    fun hallucinatedOrTooShortQuoteDoesNotVerify() {
        assertFalse(GroundedCitations.quoteVerifies("The train is free for students", note.text))
        assertFalse(GroundedCitations.quoteVerifies("train", note.text))
        assertFalse(GroundedCitations.quoteVerifies("", note.text))
    }

    @Test
    fun ellipsisJoinsOnlyInOrderVerbatimSegments() {
        assertTrue(
            GroundedCitations.quoteVerifies(
                "The train to Gdańsk … leaves at 06:12",
                note.text,
            ),
        )
        assertFalse(
            GroundedCitations.quoteVerifies(
                "leaves at 06:12 … The train to Gdańsk",
                note.text,
            ),
        )
        assertFalse(
            GroundedCitations.quoteVerifies(
                "The train to Gdańsk … and the flight is free",
                note.text,
            ),
        )
    }

    @Test
    fun gateKeepsVerifiedCitationAndStripsRejectedLine() {
        val answer = "The train costs 189 zł.\n" +
            "[cite: notes/trip.md#Budget] \"The train to Gdańsk costs 189 zł\"\n" +
            "[cite: notes/trip.md] \"Flights are reimbursed in full\""
        val result = GroundedCitations.gate(answer, listOf(note))
        assertEquals(GateDecision.ANSWER, result.decision)
        assertEquals(1, result.verified.size)
        assertEquals("notes/trip.md § Budget", result.verified[0].source.label)
        assertEquals(1, result.rejected)
        assertFalse(result.answer.contains("Flights are reimbursed"))
        assertTrue(result.answer.contains("189 zł"))
    }

    @Test
    fun gateIsNotFoundWithoutRetrievalOrVerifiedQuote() {
        val answer = "From memory: the train is free.\n" +
            "[cite: notes/trip.md] \"The train is free for students\""
        assertEquals(
            GateDecision.NOT_FOUND,
            GroundedCitations.gate(answer, listOf(note)).decision,
        )
        assertEquals(
            GateDecision.NOT_FOUND,
            GroundedCitations.gate(answer, emptyList()).decision,
        )
        assertEquals(
            GateDecision.NOT_FOUND,
            GroundedCitations.gate("No citation at all.", listOf(note)).decision,
        )
    }

    @Test
    fun pdfCitationUsesRetrievedPageNotModelLabel() {
        val answer = "Three months.\n" +
            "[cite: contract.pdf p.9] \"The notice period is three months\""
        val result = GroundedCitations.gate(answer, listOf(pdf))
        assertEquals(GateDecision.ANSWER, result.decision)
        assertEquals("contract.pdf p.3", result.verified[0].source.label)
    }

    @Test
    fun wrongSourceLabelDoesNotVerifyEvenWithRealQuote() {
        val answer = "x\n[cite: notes/other.md] \"The train to Gdańsk costs 189 zł\""
        assertEquals(
            GateDecision.NOT_FOUND,
            GroundedCitations.gate(answer, listOf(note)).decision,
        )
        val basename = "x\n[cite: trip.md] \"The train to Gdańsk costs 189 zł\""
        assertEquals(
            GateDecision.ANSWER,
            GroundedCitations.gate(basename, listOf(note)).decision,
        )
    }

    @Test
    fun parseAndStripCitationLines() {
        val answer = "Body text.\n> [cite: contract.pdf p.3] “The notice period is three months”"
        assertEquals(1, GroundedCitations.parseCitations(answer).size)
        assertEquals("Body text.", GroundedCitations.stripCitationLines(answer))
    }

    @Test
    fun headingAboveFindsNearestMarkdownHeading() {
        val lines = listOf("# Trip", "intro", "## Budget", "costs", "## Food", "pierogi")
        assertEquals("Budget", GroundedCitations.headingAbove(lines, 4))
        assertEquals("Food", GroundedCitations.headingAbove(lines, 6))
        assertEquals(null, GroundedCitations.headingAbove(listOf("plain"), 1))
    }

    @Test
    fun relevanceNeedsHalfTheQueryTerms() {
        assertTrue(GroundedCitations.isRelevant("train Gdańsk cost", note.text))
        assertFalse(GroundedCitations.isRelevant("visa passport embassy", note.text))
        assertEquals(0.0, GroundedCitations.relevanceScore("", note.text), 0.0)
    }

    @Test
    fun shortExactAlphanumericTokensPolishQuotesAndBulletsVerify() {
        val cfg = SourceFragment(
            CitationSource.Note("canary_doc2.md"),
            "Copyright 2025 limit 1000\nSECRET_PORT=44917\nCODE=A1B2\nMODE=offline",
        )
        assertTrue(GroundedCitations.quoteVerifies("44917", cfg.text))
        assertTrue(GroundedCitations.quoteVerifies("A1B2", cfg.text))
        assertFalse(GroundedCitations.quoteVerifies("4491", cfg.text))
        assertFalse(GroundedCitations.quoteVerifies("2025", cfg.text))
        assertFalse(GroundedCitations.quoteVerifies("1000", cfg.text))
        assertFalse(GroundedCitations.quoteVerifies("offline", cfg.text))

        val answer = "Port info.\n- [cite: canary_doc2.md] „44917”."
        val res = GroundedCitations.gate(answer, listOf(cfg))
        assertEquals(GateDecision.ANSWER, res.decision)
        assertEquals(1, res.verified.size)

        val pdfAnswer = "Three months.\n[cite: contract.pdf, p. 3] \"The notice period is three months\""
        assertEquals(GateDecision.ANSWER, GroundedCitations.gate(pdfAnswer, listOf(pdf)).decision)
    }

    @Test
    fun looksLikeGroundedNotFoundPreservesValidNegatedDocumentFacts() {
        assertFalse(looksLikeGroundedNotFound("The contract does not contain a penalty clause."))
        assertFalse(looksLikeGroundedNotFound("Ten plik nie zawiera błędów."))
        assertTrue(looksLikeGroundedNotFound("I could not find the code in your notes."))
        assertTrue(looksLikeGroundedNotFound("Nie znalazłem tego kodu w dokumencie."))
    }
}
