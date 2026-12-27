@file:Suppress("MaxLineLength") // Compact math test assertions.

package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MathFormatterTest {
    @Test
    fun parsesGreekSymbolsAndOperators() {
        val plain = MathFormatter.toPlainUnicode("\\alpha + \\beta \\leq \\gamma \\to \\infty")
        assertTrue(plain.contains("α"))
        assertTrue(plain.contains("β"))
        assertTrue(plain.contains("≤"))
        assertTrue(plain.contains("→"))
        assertTrue(plain.contains("∞"))
    }

    @Test
    fun parsesFractionsRadicalsScriptsAndPreservesSpaces() {
        val frac = MathFormatter.parseTree("\\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}").single() as MathNode.Frac
        assertTrue(frac.numerator.any { it is MathNode.Sqrt })
        val runs = MathFormatter.formatInlineRuns("x^2 + y^2 = r^2")
        assertTrue(runs.any { it.script == MathScriptKind.SUPER && it.text == "2" })
        val plain = runs.joinToString("") { it.text }
        assertTrue("Expected preserved spaces after superscripts: '$plain'", plain.contains(" + ") && plain.contains(" = "))

        val subRuns = MathFormatter.formatInlineRuns("a_{i,j}")
        assertEquals("i,j", subRuns.filter { it.script == MathScriptKind.SUB }.joinToString("") { it.text })
    }

    @Test
    fun parsesBigOpsWithLimitsAndMatrices() {
        val bigOp = MathFormatter.parseTree("\\sum_{i=1}^{n} i^2").first() as MathNode.BigOp
        assertEquals("∑", bigOp.symbol)
        assertNotNull(bigOp.lower)
        assertNotNull(bigOp.upper)

        val mat = MathFormatter.parseTree("\\begin{bmatrix} 1 & 2 \\\\ 3 & 4 \\end{bmatrix}").single() as MathNode.Matrix
        assertEquals("[", mat.leftDelim)
        assertEquals("]", mat.rightDelim)
        assertEquals(2, mat.rows.size)

        val spacedSum = MathFormatter.parseTree("\\sum _{i=1}^n").first() as MathNode.BigOp
        assertNotNull(spacedSum.lower)
        assertNotNull(spacedSum.upper)
        assertNotNull((MathFormatter.parseTree("x ^ 2").single() as MathNode.Script).sup)
    }

    @Test
    fun handlesMalformedAndDeepLatexSafely() {
        assertNotNull(MathFormatter.toPlainUnicode("\\frac{{{{{{a"))
        assertNotNull(MathFormatter.formatInlineRuns("\\begin{cases} x & 1"))
        assertEquals("", MathFormatter.toPlainUnicode("   "))
    }
}
