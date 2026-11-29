package tv.telvy.feature.settings

/**
 * A deliberately small, strict JSON subset for the backup format (§3.6): objects, strings, numbers and booleans only
 * (no arrays, no null), no duplicate keys, no trailing data, bounded nesting. Numbers keep their source text so the
 * reader decides whether an integer or a decimal is acceptable.
 */
internal sealed interface JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue

    data class Str(val value: String) : JsonValue

    data class Num(val text: String) : JsonValue {
        val isInteger: Boolean get() = text.none { it == '.' || it == 'e' || it == 'E' }
    }

    data class Bool(val value: Boolean) : JsonValue
}

internal class JsonFormatException(message: String) : Exception(message)

internal object StrictJson {
    private const val MaxDepth = 4

    /** Throws [JsonFormatException] for anything outside the subset. */
    fun parse(text: String): JsonValue {
        val reader = Reader(text)
        val value = reader.value(depth = 0)
        reader.skipWhitespace()
        if (!reader.atEnd) throw JsonFormatException("trailing data")
        return value
    }

    fun write(value: JsonValue): String = StringBuilder().also { it.appendJson(value) }.toString()

    private fun StringBuilder.appendJson(value: JsonValue) {
        when (value) {
            is JsonValue.Obj -> {
                append('{')
                value.fields.entries.forEachIndexed { index, (key, field) ->
                    if (index > 0) append(',')
                    appendString(key)
                    append(':')
                    appendJson(field)
                }
                append('}')
            }
            is JsonValue.Str -> appendString(value.value)
            is JsonValue.Num -> append(value.text)
            is JsonValue.Bool -> append(value.value)
        }
    }

    private fun StringBuilder.appendString(value: String) {
        append('"')
        value.forEach { c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c < ' ' -> append("\\u").append(c.code.toString(HexRadix).padStart(HexDigits, '0'))
                else -> append(c)
            }
        }
        append('"')
    }

    private class Reader(private val text: String) {
        private var pos = 0

        val atEnd: Boolean get() = pos >= text.length

        fun skipWhitespace() {
            while (!atEnd && text[pos] in " \t\r\n") pos++
        }

        fun value(depth: Int): JsonValue {
            skipWhitespace()
            if (atEnd) throw JsonFormatException("unexpected end")
            return when (val c = text[pos]) {
                '{' -> obj(depth + 1)
                '"' -> JsonValue.Str(string())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                else -> if (c == '-' || c in '0'..'9') number() else throw JsonFormatException("unexpected token")
            }
        }

        @Suppress("ThrowsCount")
        private fun obj(depth: Int): JsonValue.Obj {
            if (depth > MaxDepth) throw JsonFormatException("too deep")
            pos++
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw JsonFormatException("expected key")
                val key = string()
                if (key in fields) throw JsonFormatException("duplicate key")
                skipWhitespace()
                expect(':')
                fields[key] = value(depth)
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    '}' -> return JsonValue.Obj(fields)
                    else -> throw JsonFormatException("expected , or }")
                }
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = next()
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> out.append(escape())
                    c < ' ' -> throw JsonFormatException("control character in string")
                    else -> out.append(c)
                }
            }
        }

        @Suppress("ThrowsCount")
        private fun escape(): Char = when (next()) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (pos + HexDigits > text.length) throw JsonFormatException("bad escape")
                val hex = text.substring(pos, pos + HexDigits)
                pos += HexDigits
                if (!hex.all(::isHexDigit)) throw JsonFormatException("bad escape")
                hex.toInt(radix = HexRadix).toChar()
            }
            else -> throw JsonFormatException("bad escape")
        }

        private fun number(): JsonValue.Num {
            val match = NumberPattern.matchAt(text, pos) ?: throw JsonFormatException("bad number")
            pos += match.value.length
            return JsonValue.Num(match.value)
        }

        private fun literal(word: String, value: JsonValue): JsonValue {
            if (!text.startsWith(word, pos)) throw JsonFormatException("unexpected token")
            pos += word.length
            return value
        }

        private fun peek(): Char = if (atEnd) throw JsonFormatException("unexpected end") else text[pos]

        private fun next(): Char = peek().also { pos++ }

        private fun expect(c: Char) {
            if (next() != c) throw JsonFormatException("expected $c")
        }
    }

    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private const val HexDigits = 4
    private const val HexRadix = 16
    private val NumberPattern = Regex("-?(0|[1-9][0-9]{0,18})(\\.[0-9]{1,18})?([eE][+-]?[0-9]{1,3})?")
}
