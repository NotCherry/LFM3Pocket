package com.notcherry.lfm3pocket

import kotlin.math.abs

/**
 * Bounded arithmetic expression evaluator. Accepts digits, `+ - * / ( )`,
 * unary minus, and decimal points. No identifiers, function calls, or scripting.
 */
object SafeCalculator {
    @JvmStatic
    fun evaluate(expression: String?): Double {
        val nonNull = requireNotNull(expression) { "Expression is required" }
        val trimmed = nonNull.trim { it <= ' ' }
        require(trimmed.isNotEmpty()) { "Expression is empty" }
        require(trimmed.length <= 200) { "Expression is too long" }
        for (c in trimmed) {
            require(isAllowedChar(c)) { "Unsupported character in expression" }
        }
        val parser = Parser(trimmed)
        val value = parser.parseExpression()
        parser.expectEnd()
        require(!value.isNaN() && !value.isInfinite()) { "Expression result is not a finite number" }
        return value
    }

    @JvmStatic
    fun format(value: Double): String =
        if (value == Math.rint(value) && abs(value) < 1e15) {
            value.toLong().toString()
        } else {
            value.toString()
        }

    private fun isAllowedChar(c: Char): Boolean {
        val isOperator = c == '+' || c == '-' || c == '*' || c == '/'
        val isGrouping = c == '(' || c == ')' || c == '.'
        return Character.isDigit(c) || isOperator || isGrouping || Character.isWhitespace(c)
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                skipSpaces()
                when {
                    match('+') -> value += parseTerm()
                    match('-') -> value -= parseTerm()
                    else -> return value
                }
            }
        }

        private fun parseTerm(): Double {
            var value = parseFactor()
            while (true) {
                skipSpaces()
                when {
                    match('*') -> value *= parseFactor()
                    match('/') -> {
                        val divisor = parseFactor()
                        require(divisor != 0.0) { "Division by zero" }
                        value /= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parseFactor(): Double {
            skipSpaces()
            return when {
                match('+') -> parseFactor()
                match('-') -> -parseFactor()
                match('(') -> {
                    val value = parseExpression()
                    skipSpaces()
                    require(match(')')) { "Missing closing parenthesis" }
                    value
                }
                else -> parseNumber()
            }
        }

        private fun parseNumber(): Double {
            skipSpaces()
            val start = index
            while (index < text.length && Character.isDigit(text[index])) index++
            if (index < text.length && text[index] == '.') {
                index++
                while (index < text.length && Character.isDigit(text[index])) index++
            }
            require(start != index) { "Expected a number" }
            return try {
                text.substring(start, index).toDouble()
            } catch (_: NumberFormatException) {
                throw IllegalArgumentException("Invalid number")
            }
        }

        fun expectEnd() {
            skipSpaces()
            require(index == text.length) { "Unexpected trailing input" }
        }

        private fun skipSpaces() {
            while (index < text.length && Character.isWhitespace(text[index])) index++
        }

        private fun match(expected: Char): Boolean {
            if (index < text.length && text[index] == expected) {
                index++
                return true
            }
            return false
        }
    }
}
