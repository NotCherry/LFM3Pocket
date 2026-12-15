package com.notcherry.lfm3pocket

/** Small bounded JSON reader for the tool protocol; duplicate keys and malformed Unicode fail closed. */
@Suppress("TooManyFunctions") // Decomposed recursive-descent JSON parser.
class StrictToolJson private constructor(
    private val input: String,
    private val maxDepth: Int,
    private val maxItems: Int,
) {
    private var position: Int = 0

    private fun parseValue(depth: Int): Any? {
        require(depth <= maxDepth)
        space()
        return when (peek()) {
            '"' -> parseString()
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            else -> parseLiteralOrNumber()
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        position++
        val map = LinkedHashMap<String, Any?>()
        space()
        if (take('}')) return map
        while (true) {
            space()
            val key = parseString()
            space()
            requireChar(':')
            require(!map.containsKey(key) && map.size < maxItems)
            map[key] = parseValue(depth + 1)
            space()
            if (take('}')) return map
            requireChar(',')
        }
    }

    private fun parseArray(depth: Int): List<Any?> {
        position++
        val list = ArrayList<Any?>()
        space()
        if (take(']')) return list
        while (true) {
            require(list.size < maxItems)
            list.add(parseValue(depth + 1))
            space()
            if (take(']')) return list
            requireChar(',')
        }
    }

    private fun parseLiteralOrNumber(): Any? {
        for (literal in LITERALS) {
            if (input.startsWith(literal, position)) {
                position += literal.length
                return when (literal) {
                    "null" -> null
                    "true" -> true
                    else -> false
                }
            }
        }
        return parseNumber()
    }

    private fun parseNumber(): Number {
        val start = position
        while (position < input.length && NUMBER_CHARS.indexOf(input[position]) >= 0) position++
        val number = input.substring(start, position)
        require(number.length <= MAX_NUMBER_LENGTH && NUMBER_REGEX.matches(number))
        return if (number.indexOf('.') >= 0 || number.indexOf('e') >= 0 || number.indexOf('E') >= 0) {
            val n = number.toDouble()
            require(n.isFinite())
            n
        } else {
            number.toLong()
        }
    }

    private fun parseString(): String {
        requireChar('"')
        val out = StringBuilder()
        var ended = false
        while (position < input.length) {
            var c = input[position++]
            if (c == '"') {
                ended = true
                break
            }
            require(c.code >= MIN_PRINTABLE_CHAR)
            if (c == '\\') c = readEscape()
            out.append(c)
        }
        require(ended)
        validateSurrogates(out)
        return out.toString()
    }

    private fun readEscape(): Char =
        when (val escaped = read()) {
            '"', '\\', '/' -> escaped
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> readUnicodeEscape()
            else -> throw IllegalArgumentException("Invalid JSON escape")
        }

    private fun readUnicodeEscape(): Char {
        var code = 0
        repeat(UNICODE_HEX_DIGITS) {
            val digit = read()
            val hex = Character.digit(digit, HEX_RADIX)
            require(hex >= 0 && digit.code <= MAX_ASCII)
            code = code * HEX_RADIX + hex
        }
        return code.toChar()
    }

    private fun validateSurrogates(out: StringBuilder) {
        var i = 0
        while (i < out.length) {
            val c = out[i]
            if (Character.isHighSurrogate(c)) {
                i++
                require(i < out.length && Character.isLowSurrogate(out[i]))
            } else {
                require(!Character.isLowSurrogate(c))
            }
            i++
        }
    }

    private fun read(): Char {
        require(position < input.length)
        return input[position++]
    }

    private fun peek(): Char {
        require(position < input.length)
        return input[position]
    }

    private fun space() {
        while (position < input.length && WHITESPACE_CHARS.indexOf(input[position]) >= 0) position++
    }

    private fun take(c: Char): Boolean {
        if (position < input.length && input[position] == c) {
            position++
            return true
        }
        return false
    }

    private fun requireChar(c: Char) {
        require(take(c))
    }

    companion object {
        private const val DEFAULT_MAX_LENGTH = 8_192
        private const val DEFAULT_MAX_DEPTH = 4
        private const val DEFAULT_MAX_ITEMS = 64
        private const val MAX_NUMBER_LENGTH = 24
        private const val MIN_PRINTABLE_CHAR = 32
        private const val UNICODE_HEX_DIGITS = 4
        private const val HEX_RADIX = 16
        private const val MAX_ASCII = 127
        private const val NUMBER_CHARS = "-+0123456789.eE"
        private const val WHITESPACE_CHARS = " \t\r\n"
        private val LITERALS = arrayOf("true", "false", "null")
        private val NUMBER_REGEX = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        @JvmStatic
        fun parse(text: String?): Any? =
            parseBounded(text, DEFAULT_MAX_LENGTH, DEFAULT_MAX_DEPTH, DEFAULT_MAX_ITEMS)

        @JvmStatic
        fun parseBounded(text: String?, maxLength: Int, maxDepth: Int, maxItems: Int): Any? {
            require(text != null && text.length <= maxLength)
            val parser = StrictToolJson(text, maxDepth, maxItems)
            val value = parser.parseValue(0)
            parser.space()
            require(parser.position == text.length)
            return value
        }
    }
}
