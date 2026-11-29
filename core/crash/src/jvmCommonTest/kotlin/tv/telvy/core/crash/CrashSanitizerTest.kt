package tv.telvy.core.crash

import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CrashSanitizerTest {
    private val home = "/Users/alice"

    private fun Throwable.dump(): String = StringWriter().also { printStackTrace(PrintWriter(it)) }.toString()

    private val secrets = listOf(
        "https://x.googlevideo.com/videoplayback?sig=SIGVALUE&pot=POTVALUE&key=KEYVALUE",
        "Authorization: Bearer BEARERVALUE",
        "Cookie: SID=COOKIEVALUE",
        "{\"access_token\": \"ATVALUE\", \"refresh_token\": \"RTVALUE\"}",
        "client_secret=CSVALUE&code=CODEVALUE",
    )
    private val secretValues = listOf(
        "SIGVALUE", "POTVALUE", "KEYVALUE", "BEARERVALUE", "COOKIEVALUE", "ATVALUE", "RTVALUE", "CSVALUE", "CODEVALUE",
    )

    /** AC-1: message, every cause and every suppressed throwable are masked; traces kept; class prefix. */
    @Test
    fun ac1MasksWholeTreeAndKeepsTraces() {
        val suppressed = IllegalStateException("contact bob.smith+tv@example.co.uk at $home/Downloads/x")
        val cause = IOException("open $home/.config/telvy failed; ${secrets.joinToString(" ")}")
        val top = RuntimeException("${secrets[0]} mail alice@example.com", cause).apply { addSuppressed(suppressed) }

        val result = CrashSanitizer.sanitize(top, home)
        val dump = result.dump()

        secretValues.forEach { assertFalse(it in dump, it) }
        assertFalse("example.com" in dump || "example.co.uk" in dump)
        assertFalse(home in dump)
        assertTrue("[EMAIL]" in dump && "~/Downloads/x" in dump && "~/.config/telvy" in dump)

        assertTrue(result.message!!.startsWith("java.lang.RuntimeException: "))
        assertTrue(result.cause!!.message!!.startsWith("java.io.IOException: "))
        assertTrue(result.suppressed.single().message!!.startsWith("java.lang.IllegalStateException: "))
        assertEquals(top.stackTrace.toList(), result.stackTrace.toList())
        assertEquals(cause.stackTrace.toList(), result.cause!!.stackTrace.toList())
        assertEquals(suppressed.stackTrace.toList(), result.suppressed.single().stackTrace.toList())
        // printStackTrace shows the original type once, not the wrapper class.
        assertTrue(dump.startsWith("java.lang.RuntimeException: "))
        assertFalse("SanitizedThrowable" in dump)
    }

    /** AC-1: the message body is truncated to MAX_MESSAGE_LENGTH; a message-less throwable shows its class. */
    @Suppress("ThrowingExceptionsWithoutMessageOrCause")
    @Test
    fun ac1TruncatesAndPrefixes() {
        val result = CrashSanitizer.sanitize(IllegalArgumentException("x".repeat(10_000)))
        val body = result.message!!.removePrefix("java.lang.IllegalArgumentException: ")
        assertEquals(CrashSanitizer.MAX_MESSAGE_LENGTH, body.length)
        assertEquals("java.lang.NullPointerException", CrashSanitizer.sanitize(NullPointerException()).message)
    }

    /** AC-1: a cyclic cause chain (and a suppressed cycle) terminates. */
    @Test
    fun ac1CyclicChainTerminates() {
        val a = IllegalStateException("a access_token=SECRET")
        val b = IllegalArgumentException("b", a)
        a.initCause(b)
        a.addSuppressed(b)
        val result = CrashSanitizer.sanitize(a)
        assertFalse("SECRET" in result.dump())
        assertTrue(result.cause!!.message!!.startsWith("java.lang.IllegalArgumentException: b"))
    }

    /** AC-1: sanitizing twice (handler chains) changes nothing. */
    @Test
    fun ac1SanitizeIsIdempotent() {
        val once = CrashSanitizer.sanitize(IOException("x"), home)
        assertSame(once, CrashSanitizer.sanitize(once, home))
        val wrapped = CrashSanitizer.sanitize(RuntimeException("outer", once))
        assertEquals("java.io.IOException: x", wrapped.cause!!.message)
    }

    /** AC-1: sanitizeText applies the same rules to a single string. */
    @Test
    fun ac1SanitizeText() {
        assertEquals(
            "~/x [EMAIL] access_token=[REDACTED]",
            CrashSanitizer.sanitizeText("$home/x a@b.io access_token=1", home),
        )
        // Windows: either separator style, case-insensitive.
        assertEquals(
            "~\\x and ~/y",
            CrashSanitizer.sanitizeText("C:\\Users\\Alice\\x and C:/Users/Alice/y", "c:\\users\\alice"),
        )
    }

    /** AC-2: a throwable whose message/toString throws yields "[REDACTED]" with the original stack trace. */
    @Test
    fun ac2NeverThrows() {
        val hostile = object : RuntimeException() {
            override val message: String get() = error("boom")

            override fun toString(): String = error("boom")
        }
        val result = CrashSanitizer.sanitize(hostile, home)
        assertEquals("[REDACTED]", result.message)
        assertEquals(hostile.stackTrace.toList(), result.stackTrace.toList())
    }
}
