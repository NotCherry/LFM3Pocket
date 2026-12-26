package com.notcherry.lfm3pocket

import org.junit.Assert.*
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
    fun parsesFractionsRadicalsAndScripts() {
        val tree = MathFormatter.parseTree("\\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}")
        val frac = tree.single() as MathNode.Frac
        assertTrue(frac.numerator.any { it is MathNode.Sqrt })
        val runs = MathFormatter.formatInlineRuns("x^2 + a_{i,j}")
        assertTrue(runs.any { it.script == MathScriptKind.SUPER && it.text == "2" })
        assertEquals(
            "i,j",
            runs.filter { it.script == MathScriptKind.SUB }.joinToString("") { it.text },
        )
    }

    @Test
    fun parsesBigOpsWithLimitsAndMatrices() {
        val sumTree = MathFormatter.parseTree("\\sum_{i=1}^{n} i^2")
        val bigOp = sumTree.first() as MathNode.BigOp
        assertEquals("∑", bigOp.symbol)
        assertNotNull(bigOp.lower)
        assertNotNull(bigOp.upper)

        val matrixTree = MathFormatter.parseTree("\\begin{bmatrix} 1 & 2 \\\\ 3 & 4 \\end{bmatrix}")
        val mat = matrixTree.single() as MathNode.Matrix
        assertEquals("[", mat.leftDelim)
        assertEquals("]", mat.rightDelim)
        assertEquals(2, mat.rows.size)
        assertEquals(2, mat.rows[0].size)

        val spacedSum = MathFormatter.parseTree("\\sum _{i=1}^n").first() as MathNode.BigOp
        assertEquals("∑", spacedSum.symbol)
        assertNotNull(spacedSum.lower)
        assertNotNull(spacedSum.upper)

        val spacedPow = MathFormatter.parseTree("x ^ 2").single() as MathNode.Script
        assertNotNull(spacedPow.sup)
    }

    @Test
    fun handlesMalformedAndDeepLatexSafely() {
        assertNotNull(MathFormatter.toPlainUnicode("\\frac{{{{{{a"))
        assertNotNull(MathFormatter.formatInlineRuns("\\begin{cases} x & 1"))
        assertEquals("", MathFormatter.toPlainUnicode("   "))
    }
}
