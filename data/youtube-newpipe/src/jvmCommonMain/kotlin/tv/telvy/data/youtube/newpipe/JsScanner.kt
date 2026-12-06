// A hand-written tokenizer: flat character dispatch reads better than split helpers.
@file:Suppress("TooManyFunctions", "NestedBlockDepth", "ComplexCondition", "CyclomaticComplexMethod")

package tv.telvy.data.youtube.newpipe

/** Malformed JS for [JsScanner]: unterminated literal or comment, or nesting beyond its limits. */
internal class JsSyntaxException(message: String) : Exception(message)

/**
 * A forward-only JS tokenizer over `src[pos, end)` (signed-in-streams §3.3 step 3.1). It knows strings, template
 * literals (with nested `${…}`), comments and regex literals; a `/` starts a regex or is a division depending on the
 * previous significant token. Tokens are reported as ranges, nothing is copied, and every character is visited a
 * bounded number of times, so it runs in linear time without recursion over the input (only nested templates
 * recurse, up to [MAX_TEMPLATE_DEPTH]).
 */
internal class JsScanner(
    private val src: String,
    private var pos: Int,
    private val end: Int = src.length,
    private val templateDepth: Int = 0,
) {
    enum class Kind { Identifier, Number, StringLiteral, Template, Regex, Punctuator }

    var kind: Kind = Kind.Punctuator
        private set
    var start: Int = pos
        private set
    var tokenEnd: Int = pos
        private set

    private var regexAllowed = true

    /** The current token is the punctuator [c]. */
    fun isPunct(c: Char): Boolean = kind == Kind.Punctuator && tokenEnd - start == 1 && src[start] == c

    fun isIdentifier(name: String): Boolean =
        kind == Kind.Identifier && tokenEnd - start == name.length && src.startsWith(name, start)

    fun text(): String = src.substring(start, tokenEnd)

    /** Advances to the next token; false at the end of the range. */
    @Suppress("CyclomaticComplexMethod")
    fun next(): Boolean {
        skipWhitespaceAndComments()
        if (pos >= end) return false
        start = pos
        val c = src[pos]
        when {
            c == '"' || c == '\'' -> {
                pos = skipString(pos, c)
                finish(Kind.StringLiteral, regexAfter = false)
            }
            c == '`' -> {
                pos = skipTemplate(pos)
                finish(Kind.Template, regexAfter = false)
            }
            c == '/' && regexAllowed -> {
                pos = skipRegex(pos)
                finish(Kind.Regex, regexAfter = false)
            }
            isIdentifierStart(c) -> {
                pos++
                while (pos < end && isIdentifierPart(src[pos])) pos++
                val keyword =
                    pos - start in 2..MAX_KEYWORD_LENGTH && src.substring(start, pos) in KeywordsBeforeExpression
                finish(Kind.Identifier, regexAfter = keyword)
            }
            c.isDigit() || (c == '.' && pos + 1 < end && src[pos + 1].isDigit()) -> {
                pos = skipNumber(pos)
                finish(Kind.Number, regexAfter = false)
            }
            (c == '+' || c == '-') && pos + 1 < end && src[pos + 1] == c -> {
                pos += 2
                // `a++ / b`: a division follows a postfix operator.
                finish(Kind.Punctuator, regexAfter = false)
            }
            else -> {
                pos++
                finish(Kind.Punctuator, regexAfter = c != ')' && c != ']' && c != '}')
            }
        }
        return true
    }

    private fun finish(kind: Kind, regexAfter: Boolean) {
        this.kind = kind
        tokenEnd = pos
        regexAllowed = regexAfter
    }

    private fun skipWhitespaceAndComments() {
        while (pos < end) {
            val c = src[pos]
            when {
                c.isWhitespace() -> pos++
                c == '/' && pos + 1 < end && src[pos + 1] == '/' -> {
                    val newline = src.indexOf('\n', pos + 2)
                    pos = if (newline < 0 || newline >= end) end else newline + 1
                }
                c == '/' && pos + 1 < end && src[pos + 1] == '*' -> {
                    val close = src.indexOf("*/", pos + 2)
                    if (close < 0 || close + 2 > end) throw JsSyntaxException("unterminated comment")
                    pos = close + 2
                }
                else -> return
            }
        }
    }

    private fun skipString(from: Int, quote: Char): Int {
        var i = from + 1
        while (i < end) {
            when (src[i]) {
                '\\' -> i += 2
                quote -> return i + 1
                '\n' -> throw JsSyntaxException("unterminated string")
                else -> i++
            }
        }
        throw JsSyntaxException("unterminated string")
    }

    private fun skipTemplate(from: Int): Int {
        var i = from + 1
        while (i < end) {
            when (src[i]) {
                '\\' -> i += 2
                '`' -> return i + 1
                '$' -> i = if (i + 1 < end && src[i + 1] == '{') skipTemplateExpression(i + 2) else i + 1
                else -> i++
            }
        }
        throw JsSyntaxException("unterminated template")
    }

    /** Skips `…}` of a `${…}` starting at [from]; returns the index after the closing brace. */
    private fun skipTemplateExpression(from: Int): Int {
        if (templateDepth >= MAX_TEMPLATE_DEPTH) throw JsSyntaxException("templates nested too deeply")
        val inner = JsScanner(src, from, end, templateDepth + 1)
        var depth = 0
        while (inner.next()) {
            when {
                inner.isPunct('{') -> depth++
                inner.isPunct('}') -> if (depth == 0) return inner.tokenEnd else depth--
            }
        }
        throw JsSyntaxException("unterminated template expression")
    }

    private fun skipRegex(from: Int): Int {
        var i = from + 1
        var inClass = false
        while (i < end) {
            when (src[i]) {
                '\\' -> i += 2
                '[' -> {
                    inClass = true
                    i++
                }
                ']' -> {
                    inClass = false
                    i++
                }
                '\n' -> throw JsSyntaxException("unterminated regex")
                '/' -> {
                    i++
                    if (!inClass) {
                        while (i < end && isIdentifierPart(src[i])) i++
                        return i
                    }
                }
                else -> i++
            }
        }
        throw JsSyntaxException("unterminated regex")
    }

    private fun skipNumber(from: Int): Int {
        var i = from
        while (i < end) {
            val c = src[i]
            val exponentSign = (c == '+' || c == '-') && i > from && (src[i - 1] == 'e' || src[i - 1] == 'E') &&
                !src.startsWith("0x", from) && !src.startsWith("0X", from)
            if (c.isLetterOrDigit() || c == '.' || c == '_' || exponentSign) i++ else break
        }
        return i
    }

    companion object {
        const val MAX_TEMPLATE_DEPTH = 32
        private const val MAX_KEYWORD_LENGTH = 10

        /** After these keywords an expression (and so a regex literal) may start. */
        private val KeywordsBeforeExpression = setOf(
            "return", "typeof", "case", "in", "of", "new", "delete", "void", "throw", "else", "do", "instanceof",
            "yield", "await",
        )

        fun isIdentifierStart(c: Char): Boolean = c == '_' || c == '$' || c.isLetter()

        fun isIdentifierPart(c: Char): Boolean = c == '_' || c == '$' || c.isLetterOrDigit()
    }
}
