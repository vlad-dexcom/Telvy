// A hand-written structural matcher over JS tokens: early returns and inline token checks read better than splitting
// every pattern into helpers.
@file:Suppress(
    "TooManyFunctions",
    "ReturnCount",
    "CyclomaticComplexMethod",
    "NestedBlockDepth",
    "ComplexCondition",
    "LoopWithTooManyJumpStatements",
    "MagicNumber",
)

package tv.telvy.data.youtube.newpipe

/** Failure kinds of [PlayerJsDeobfuscator] (signed-in-streams §3.3 table). Labels are safe to log. */
internal enum class PlayerJsFailure(val label: String) {
    Structure("structure"),
    NoSolver("no solver"),
    Evaluation("evaluation"),
    SelfCheck("self-check"),
    Solve("solve"),
    InvalidOutput("output"),

    /** Not enough free heap for the transient peak of an evaluation (`NewPipeConfig.playerJsHeapHeadroom`). */
    Heap("heap"),

    /** The player JS is larger than `NewPipeConfig.maxPlayerJsBytes` (bounds compile time and heap). */
    Size("size"),
}

/** Never carries a cause or any input/output value: the message is `player js <id>: <kind>` (AC-4, AC-17). */
internal class PlayerJsException(val failure: PlayerJsFailure, playerId: String) :
    Exception("player js $playerId: ${failure.label}")

/** The script to evaluate in the sandbox, with `_telvy.solvers` appended; see [PlayerJsPreprocessor]. */
internal class PreparedPlayerScript(
    val script: String,
    val signatureTimestamp: Int,
    val solverCount: Int,
    val statements: Int,
    val dropped: Int,
)

/**
 * Turns a `tv-player-ias` player JS into a sandbox script that exposes its `n`/sig solvers (signed-in-streams §3.3
 * step 3). Pure Kotlin, never executes JS. Linear in the input: statements are found by [JsScanner]; regexes only
 * run on single function statements or on short prefixes, never over the whole file.
 *
 * Concepts follow yt-dlp's `ejs` solver (Unlicense) and SmartTube; no code of either is used.
 */
internal object PlayerJsPreprocessor {
    fun preprocess(src: String, playerId: String): PreparedPlayerScript {
        fun fail(kind: PlayerJsFailure): Nothing = throw PlayerJsException(kind, playerId)
        return try {
            val bodyStart = wrapperBodyStart(src) ?: fail(PlayerJsFailure.Structure)
            val sts = signatureTimestamp(src) ?: fail(PlayerJsFailure.Structure)
            val body = splitBody(src, bodyStart) ?: fail(PlayerJsFailure.Structure)
            val tailEnd = wrapperTailEnd(src, body.end) ?: fail(PlayerJsFailure.Structure)
            val heads = body.statements.map { head(src, it) }
            val pool = findPool(src, body.statements.take(POOL_STATEMENTS))
            val helpers = heads.filter { it.isPrototypeHelper }.mapNotNull { it.chain }.toHashSet()
            val candidates = heads.mapNotNull { candidate(src, it, pool) }
            if (candidates.isEmpty()) fail(PlayerJsFailure.NoSolver)
            assemble(src, bodyStart, body, tailEnd, heads, helpers, candidates, sts)
        } catch (@Suppress("SwallowedException") e: JsSyntaxException) {
            // Its message may quote nothing sensitive, but failures never carry causes (AC-4).
            fail(PlayerJsFailure.Structure)
        }
    }

    // ---- wrapper -------------------------------------------------------------------------------------------------

    private val WrapperStart = Regex("""\(function\(([\w$]*)\)\{""")

    private fun wrapperBodyStart(src: String): Int? {
        val match = WrapperStart.find(src.take(WRAPPER_SEARCH_CHARS)) ?: return null
        if (match.range.first > WRAPPER_MAX_OFFSET) return null
        return match.range.last + 1
    }

    /** After the body's `}`: `)(_yt_player);` or `).call(this);`. Returns the end of that statement. */
    private fun wrapperTailEnd(src: String, bodyEnd: Int): Int? {
        val scanner = JsScanner(src, bodyEnd + 1)
        if (!scanner.next() || !scanner.isPunct(')')) return null
        if (!scanner.next() || !(scanner.isPunct('(') || scanner.isPunct('.'))) return null
        var depth = if (scanner.isPunct('(')) 1 else 0
        while (scanner.next()) {
            when {
                scanner.isPunct('(') || scanner.isPunct('[') || scanner.isPunct('{') -> depth++
                scanner.isPunct(')') || scanner.isPunct(']') || scanner.isPunct('}') -> depth--
                scanner.isPunct(';') && depth == 0 -> return scanner.tokenEnd
            }
        }
        return if (depth == 0) src.length else null
    }

    private fun signatureTimestamp(src: String): Int? {
        var from = 0
        while (true) {
            val at = src.indexOf(STS_KEY, from)
            if (at < 0) return null
            var i = at + STS_KEY.length
            val digitsStart = i
            while (i < src.length && src[i].isDigit() && i - digitsStart <= MAX_STS_DIGITS) i++
            val value = src.substring(digitsStart, i).toIntOrNull()
            if (value != null) return value.takeIf { it in STS_RANGE }
            from = at + 1
        }
    }

    // ---- statements ----------------------------------------------------------------------------------------------

    class Statement(val start: Int, val end: Int)

    class Body(val statements: List<Statement>, val end: Int)

    /** Splits the wrapper body into top-level statements; [Body.end] is the index of the body's closing `}`. */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    private fun splitBody(src: String, bodyStart: Int): Body? {
        val statements = ArrayList<Statement>()
        val scanner = JsScanner(src, bodyStart)
        var depth = 0
        var stmtStart = -1
        var blockStatement = false
        while (scanner.next()) {
            if (stmtStart < 0) {
                if (depth == 0 && scanner.isPunct('}')) return Body(statements, scanner.start)
                stmtStart = scanner.start
                blockStatement = scanner.kind == JsScanner.Kind.Identifier && scanner.text() in BlockKeywords
            }
            when {
                scanner.isPunct('(') || scanner.isPunct('[') || scanner.isPunct('{') -> depth++
                scanner.isPunct(')') || scanner.isPunct(']') || scanner.isPunct('}') -> {
                    if (depth == 0) {
                        // The body ends inside an unterminated statement (ASI): keep it.
                        statements += Statement(stmtStart, scanner.start)
                        return Body(statements, scanner.start)
                    }
                    depth--
                    if (depth == 0 && blockStatement && scanner.isPunct('}') && !continuesAfterBlock(src, scanner)) {
                        statements += Statement(stmtStart, scanner.tokenEnd)
                        stmtStart = -1
                    }
                }
                // `if(a)b;else c;` is one statement.
                scanner.isPunct(';') && depth == 0 && !followedByElse(src, scanner) -> {
                    statements += Statement(stmtStart, scanner.tokenEnd)
                    stmtStart = -1
                }
            }
        }
        return null
    }

    private fun followedByElse(src: String, scanner: JsScanner): Boolean {
        val peek = JsScanner(src, scanner.tokenEnd)
        return peek.next() && peek.isIdentifier("else")
    }

    /**
     * After the `}` of a declaration or control statement only `else`/`catch`/`finally` continue it; anything else
     * (even `(`, as in `function a(){}(0,b)()`) starts a new top-level statement that the filter must see.
     */
    private fun continuesAfterBlock(src: String, scanner: JsScanner): Boolean {
        val peek = JsScanner(src, scanner.tokenEnd)
        return peek.next() && peek.kind == JsScanner.Kind.Identifier && peek.text() in ContinuationKeywords
    }

    enum class HeadKind { Declaration, Control, StringOnly, Assignment, Call, Other }

    /**
     * The shape of one top-level statement. [chain] is the assigned/called member chain (`a.b[c[0]]`) or the
     * declared function name; [functionName] is set when the statement defines a function ([isPrototypeHelper] when
     * its body assigns `….prototype`).
     */
    class Head(
        val statement: Statement,
        val kind: HeadKind,
        val chain: String?,
        val functionName: String?,
        val isPrototypeHelper: Boolean,
    )

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun head(src: String, statement: Statement): Head {
        fun result(kind: HeadKind, chain: String? = null, function: String? = null, helper: Boolean = false) =
            Head(statement, kind, chain, function, helper)

        val sc = JsScanner(src, statement.start, statement.end)
        if (!sc.next()) return result(HeadKind.Other)
        if (sc.kind == JsScanner.Kind.StringLiteral) {
            val only = !sc.next() || (sc.isPunct(';') && !sc.next())
            return result(if (only) HeadKind.StringOnly else HeadKind.Other)
        }
        if (sc.kind != JsScanner.Kind.Identifier) return result(HeadKind.Other)
        val first = sc.text()
        if (first == "function") {
            val name = if (sc.next() && sc.kind == JsScanner.Kind.Identifier) sc.text() else null
            return result(HeadKind.Declaration, name, name, name != null && assignsPrototype(src, statement))
        }
        if (first in DeclarationKeywords) {
            // `var a=function(…){…}` names a function (its first declarator only). It is a prototype helper only as
            // the statement's single declarator, so a helper body can't belong to another declarator.
            val name = if (sc.next() && sc.kind == JsScanner.Kind.Identifier) sc.text() else null
            val isFunction = name != null && sc.next() && sc.isPunct('=') && sc.next() && sc.isIdentifier("function")
            val helper = isFunction && endsAfterFunction(sc) && assignsPrototype(src, statement)
            return result(HeadKind.Declaration, name.takeIf { helper }, name.takeIf { isFunction }, helper)
        }
        if (first in ControlKeywords) return result(HeadKind.Control)
        val chainStart = sc.start
        var chainEnd = sc.tokenEnd
        while (true) {
            if (!sc.next()) return result(HeadKind.Other)
            when {
                sc.isPunct('.') -> {
                    if (!sc.next() || sc.kind != JsScanner.Kind.Identifier) return result(HeadKind.Other)
                    chainEnd = sc.tokenEnd
                }
                sc.isPunct('[') -> {
                    var depth = 1
                    while (depth > 0) {
                        if (!sc.next()) return result(HeadKind.Other)
                        if (sc.isPunct('[')) depth++ else if (sc.isPunct(']')) depth--
                    }
                    chainEnd = sc.tokenEnd
                }
                else -> break
            }
        }
        val chain = src.substring(chainStart, chainEnd)
        return when {
            sc.isPunct('=') && sc.tokenEnd < statement.end && src[sc.tokenEnd] != '=' && src[sc.tokenEnd] != '>' -> {
                val isFunction = sc.next() && sc.isIdentifier("function")
                result(
                    HeadKind.Assignment,
                    chain,
                    chain.takeIf { isFunction },
                    isFunction && assignsPrototype(src, statement),
                )
            }
            sc.isPunct('(') -> result(HeadKind.Call, chain)
            else -> result(HeadKind.Other)
        }
    }

    /** With [sc] on `function`: the function's body is followed only by an optional `;`. */
    private fun endsAfterFunction(sc: JsScanner): Boolean {
        var depth = 0
        var opened = false
        while (sc.next()) {
            when {
                sc.isPunct('{') -> {
                    depth++
                    opened = true
                }
                sc.isPunct('}') -> if (--depth == 0 && opened) return !sc.next() || (sc.isPunct(';') && !sc.next())
            }
        }
        return false
    }

    private fun assignsPrototype(src: String, statement: Statement): Boolean {
        var from = statement.start
        while (true) {
            val at = indexOfWithin(src, ".prototype", from, statement.end)
            if (at < 0) return false
            var i = at + ".prototype".length
            while (i < statement.end && src[i] == ' ') i++
            if (i + 1 < statement.end && src[i] == '=' && src[i + 1] != '=') return true
            from = at + 1
        }
    }

    /** [String.indexOf] limited to `src[from, end)`, so per-statement searches stay linear overall. */
    private fun indexOfWithin(src: String, needle: String, from: Int, end: Int): Int {
        var i = from
        val last = end - needle.length
        while (i <= last) {
            if (src.regionMatches(i, needle, 0, needle.length)) return i
            i++
        }
        return -1
    }

    private fun keep(head: Head, helpers: Set<String>): Boolean = when (head.kind) {
        HeadKind.Declaration, HeadKind.Control, HeadKind.StringOnly, HeadKind.Assignment -> true
        HeadKind.Call -> head.chain in helpers
        HeadKind.Other -> false
    }

    // ---- string pool ---------------------------------------------------------------------------------------------

    /** The pool name and the indices of `set`, `alr`, `yes` in it. */
    class Pool(val name: String, val set: Int, val alr: Int, val yes: Int)

    private fun findPool(src: String, statements: List<Statement>): Pool? {
        statements.forEach { statement -> poolIn(src, statement)?.let { return it } }
        return null
    }

    /** `p='…'.split(';')` or `p=['…','…',…]` (≥ [MIN_ARRAY_POOL] strings) containing `set`, `alr` and `yes`. */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    private fun poolIn(src: String, statement: Statement): Pool? {
        val sc = JsScanner(src, statement.start, statement.end)
        // A ring of the last tokens: kind and range.
        val kinds = arrayOfNulls<JsScanner.Kind>(RING)
        val starts = IntArray(RING)
        val ends = IntArray(RING)
        var count = 0
        fun at(back: Int): Int = (count - 1 - back).mod(RING)
        fun isPunct(back: Int, c: Char) = count > back && kinds[at(back)] == JsScanner.Kind.Punctuator &&
            ends[at(back)] - starts[at(back)] == 1 && src[starts[at(back)]] == c
        fun isKind(back: Int, kind: JsScanner.Kind) = count > back && kinds[at(back)] == kind
        while (sc.next()) {
            val slot = count.mod(RING)
            kinds[slot] = sc.kind
            starts[slot] = sc.start
            ends[slot] = sc.tokenEnd
            count++
            // Ident = String . split ( String )
            if (isPunct(0, ')') && isKind(1, JsScanner.Kind.StringLiteral) && isPunct(2, '(') &&
                isKind(3, JsScanner.Kind.Identifier) && src.substring(starts[at(3)], ends[at(3)]) == "split" &&
                isPunct(4, '.') && isKind(5, JsScanner.Kind.StringLiteral) && isPunct(6, '=') &&
                isKind(7, JsScanner.Kind.Identifier)
            ) {
                val separator = unquote(src, starts[at(1)], ends[at(1)])
                if (separator.length == 1) {
                    val parts = unquote(src, starts[at(5)], ends[at(5)]).split(separator)
                    pool(src.substring(starts[at(7)], ends[at(7)]), parts)?.let { return it }
                }
            }
            // Ident = [ String , String , … ]
            if (isPunct(0, '[') && isPunct(1, '=') && isKind(2, JsScanner.Kind.Identifier)) {
                val name = src.substring(starts[at(2)], ends[at(2)])
                val parts = ArrayList<String>()
                var expectString = true
                while (sc.next()) {
                    val ok = if (expectString) sc.kind == JsScanner.Kind.StringLiteral else sc.isPunct(',')
                    if (!ok) break
                    if (expectString) parts += unquote(src, sc.start, sc.tokenEnd)
                    expectString = !expectString
                }
                if (sc.isPunct(']') && parts.size >= MIN_ARRAY_POOL) pool(name, parts)?.let { return it }
                count = 0
            }
        }
        return null
    }

    private fun pool(name: String, parts: List<String>): Pool? {
        val set = parts.indexOf("set")
        val alr = parts.indexOf("alr")
        val yes = parts.indexOf("yes")
        return if (set >= 0 && alr >= 0 && yes >= 0) Pool(name, set, alr, yes) else null
    }

    @Suppress("MagicNumber")
    private fun unquote(src: String, start: Int, end: Int): String {
        val out = StringBuilder(end - start)
        var i = start + 1
        while (i < end - 1) {
            val c = src[i]
            if (c != '\\') {
                out.append(c)
                i++
                continue
            }
            val d = src[i + 1]
            i += 2
            when (d) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'v' -> out.append('\u000B')
                '0' -> out.append('\u0000')
                'x' -> {
                    out.append(src.substring(i, minOf(i + 2, end)).toIntOrNull(16)?.toChar() ?: 'x')
                    i += 2
                }
                'u' -> {
                    out.append(src.substring(i, minOf(i + 4, end)).toIntOrNull(16)?.toChar() ?: 'u')
                    i += 4
                }
                '\n' -> Unit
                else -> out.append(d)
            }
        }
        return out.toString()
    }

    // ---- solver candidates ---------------------------------------------------------------------------------------

    /** A solver function: [name] is a member chain; masked candidates get [selectors] as leading arguments. */
    class Candidate(val name: String, val selectors: Pair<Int, Int>?)

    private fun candidate(src: String, head: Head, pool: Pool?): Candidate? {
        val name = head.functionName ?: return null
        val text = src.substring(head.statement.start, head.statement.end)
        if (hasDirectAlrYes(text)) return Candidate(name, null)
        if (pool == null || !hasNewWithTrue(text)) return null
        return pooledCandidate(src, text, name, pool)
    }

    /** A statement `x.y("alr","yes")` directly inside a block (after `;` or `{`). */
    private fun hasDirectAlrYes(text: String): Boolean {
        for (literal in AlrYesLiterals) {
            var from = 0
            while (true) {
                val at = text.indexOf(literal, from)
                if (at < 0) break
                from = at + 1
                var i = at - 1
                if (i < 0 || text[i] != '(') continue
                i = skipIdentifierBackwards(text, i - 1) ?: continue
                if (i < 0 || text[i] != '.') continue
                i = skipIdentifierBackwards(text, i - 1) ?: continue
                if (i >= 0 && (text[i] == ';' || text[i] == '{')) return true
            }
        }
        return false
    }

    /** Index before the identifier ending at [end] (inclusive), or null if there is none. */
    private fun skipIdentifierBackwards(text: String, end: Int): Int? {
        var i = end
        while (i >= 0 && JsScanner.isIdentifierPart(text[i])) i--
        return if (i == end) null else i
    }

    /** `new X(…, true)` or `new X(…, !0)`. */
    private fun hasNewWithTrue(text: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf("new ", from)
            if (at < 0) return false
            from = at + 1
            var i = at + "new ".length
            while (i < text.length && (JsScanner.isIdentifierPart(text[i]) || text[i] == '.')) i++
            if (i >= text.length || text[i] != '(') continue
            var depth = 0
            var close = -1
            var j = i
            while (j < text.length) {
                when (text[j]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) {
                        close = j
                        break
                    }
                }
                j++
            }
            if (close < 0) continue
            val args = text.substring(i, close)
            if (args.endsWith(",!0") || args.endsWith(",true")) return true
        }
    }

    private fun pooledCandidate(src: String, text: String, name: String, pool: Pool): Candidate? {
        val p = Regex.escape(pool.name)
        val index = """$p\[(?:([\w$]+)\^)?(\d+)(?:\^([\w$]+))?\]"""
        val call = Regex("""\[$index\]\($index,$index\)""")
        for (match in call.findAll(text)) {
            val g = match.groupValues
            val k1 = g[2].toIntOrNull() ?: continue
            val k2 = g[5].toIntOrNull() ?: continue
            val k3 = g[8].toIntOrNull() ?: continue
            if (k1 xor k2 != pool.set xor pool.alr || k2 xor k3 != pool.alr xor pool.yes) continue
            val masked = listOf(1, 3, 4, 6, 7, 9).any { g[it].isNotEmpty() }
            if (!masked) return if (k1 == pool.set) Candidate(name, null) else null
            val key = k1 xor pool.set
            return selectorsFor(src, name.substringAfterLast('.'), key)?.let { Candidate(name, it) }
        }
        return null
    }

    /** First call site `name(a0,a1,…` in [src] with `a0^a1`, `a0+a1` or `a0-a1` equal to [key]. */
    private fun selectorsFor(src: String, simpleName: String, key: Int): Pair<Int, Int>? {
        val needle = "$simpleName("
        var from = 0
        while (true) {
            val at = src.indexOf(needle, from)
            if (at < 0) return null
            from = at + 1
            if (at > 0 && JsScanner.isIdentifierPart(src[at - 1])) continue
            var i = at + needle.length
            val a0 = readInt(src, i) ?: continue
            i = a0.second
            if (i >= src.length || src[i] != ',') continue
            val a1 = readInt(src, i + 1) ?: continue
            i = a1.second
            if (i >= src.length || (src[i] != ',' && src[i] != ')')) continue
            val x = a0.first
            val y = a1.first
            if (x xor y == key || x + y == key || x - y == key) return x to y
        }
    }

    private fun readInt(src: String, from: Int): Pair<Int, Int>? {
        var i = from
        while (i < src.length && src[i].isDigit() && i - from < MAX_INT_DIGITS) i++
        if (i == from) return null
        return src.substring(from, i).toInt() to i
    }

    // ---- assembly ------------------------------------------------------------------------------------------------

    @Suppress("LongParameterList")
    private fun assemble(
        src: String,
        bodyStart: Int,
        body: Body,
        tailEnd: Int,
        heads: List<Head>,
        helpers: Set<String>,
        candidates: List<Candidate>,
        sts: Int,
    ): PreparedPlayerScript {
        val out = StringBuilder(src.length + EXPORT_RESERVE)
        out.append(STUBS)
        out.append(src, 0, bodyStart)
        var dropped = 0
        heads.forEach { head ->
            if (keep(head, helpers)) {
                out.append(src, head.statement.start, head.statement.end)
                val last = src[head.statement.end - 1]
                if (last != ';' && last != '}') out.append(';')
                out.append('\n')
            } else {
                dropped++
            }
        }
        out.append(exportSolvers(candidates))
        out.append(src, body.end, tailEnd)
        out.append('\n')
        return PreparedPlayerScript(out.toString(), sts, candidates.size, heads.size, dropped)
    }

    /**
     * One function per candidate: builds the URL object from a fixed dummy URL with `s` = sig, sets `n`, runs the
     * first prototype method other than `constructor`/`set`/`get`/`clone`, and returns `[s, n]` unconverted (the
     * caller accepts only JS strings, AC-16).
     */
    private fun exportSolvers(candidates: List<Candidate>): String = buildString {
        append("_telvy.solvers=[")
        candidates.forEach { candidate ->
            val selectors = candidate.selectors?.let { "${it.first},${it.second}," }.orEmpty()
            append("function(sig,n){var url=(").append(candidate.name).append(")(").append(selectors)
            append("\"https://www.youtube.com/watch?v=telvy\",\"s\",sig?encodeURIComponent(sig):undefined);")
            append("url.set(\"n\",n);var proto=Object.getPrototypeOf(url);")
            append("var keys=Object.keys(proto).concat(Object.getOwnPropertyNames(proto));")
            append("for(var i=0;i<keys.length;i++){var k=keys[i];")
            append("if(k!=='constructor'&&k!=='set'&&k!=='get'&&k!=='clone'&&typeof url[k]==='function')")
            append("{url[k]();break;}}")
            append("var s=url.get(\"s\");return [typeof s==='string'?decodeURIComponent(s):s,url.get(\"n\")];},")
        }
        append("];\n")
    }

    /** Plain objects only: no network, timers or Java (signed-in-streams §3.3 step 3.6, AC-16). */
    private const val STUBS = "var _telvy={};var XMLHttpRequest={prototype:{}};" +
        "var location={hash:'',host:'www.youtube.com',hostname:'www.youtube.com'," +
        "href:'https://www.youtube.com/watch?v=telvy',origin:'https://www.youtube.com',password:'',pathname:'/watch'," +
        "port:'',protocol:'https:',search:'?v=telvy',username:''};var document={};var navigator={};" +
        "var self=this;var window=this;\n"

    private const val WRAPPER_SEARCH_CHARS = 300
    private const val WRAPPER_MAX_OFFSET = 200
    private const val STS_KEY = "signatureTimestamp:"
    private const val MAX_STS_DIGITS = 9
    private val STS_RANGE = 18_000..99_999
    private const val POOL_STATEMENTS = 40
    private const val MIN_ARRAY_POOL = 500
    private const val RING = 8
    private const val MAX_INT_DIGITS = 9
    private const val EXPORT_RESERVE = 4_096
    private val AlrYesLiterals = listOf("\"alr\",\"yes\")", "'alr','yes')")
    private val BlockKeywords = setOf("function", "if", "for", "try", "while", "switch")
    private val ContinuationKeywords = setOf("else", "catch", "finally")
    private val DeclarationKeywords = setOf("var", "let", "const")
    private val ControlKeywords = setOf("if", "for", "try", "while", "switch", "do")
}
