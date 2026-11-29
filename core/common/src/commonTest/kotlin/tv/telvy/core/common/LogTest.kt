package tv.telvy.core.common

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LogTest {
    private data class Entry(val level: LogLevel, val tag: String, val message: String, val throwable: Throwable?)

    private val entries = mutableListOf<Entry>()
    private lateinit var previousSink: LogSink
    private lateinit var previousLevel: LogLevel

    @BeforeTest
    fun setUp() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = LogSink { level, tag, message, throwable -> entries += Entry(level, tag, message, throwable) }
    }

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    @Test
    fun ac2DefaultMinLevelIsWarn() {
        assertEquals(LogLevel.Warn, previousLevel)
    }

    @Test
    fun ac2MessagesBelowMinLevelAreDroppedWithoutEvaluatingLambda() {
        Log.minLevel = LogLevel.Warn
        var evaluated = false
        Log.d("T") {
            evaluated = true
            "debug"
        }
        Log.i("T") {
            evaluated = true
            "info"
        }
        assertFalse(evaluated)
        assertTrue(entries.isEmpty())

        Log.w("T") { "warn" }
        Log.e("T") { "error" }
        assertEquals(listOf(LogLevel.Warn, LogLevel.Error), entries.map { it.level })
    }

    @Test
    fun ac2LowerMinLevelLetsDebugThrough() {
        Log.minLevel = LogLevel.Debug
        Log.d("T") { "debug" }
        Log.i("T") { "info" }
        assertEquals(listOf("debug", "info"), entries.map { it.message })
    }

    @Test
    fun ac3EveryMessageIsRedactedBeforeReachingTheSink() {
        Log.minLevel = LogLevel.Verbose
        Log.d("T") { "Authorization: Bearer ya29.secretvalue" }
        Log.i("T") { "GET https://x.googlevideo.com/videoplayback?sig=SECRETSIG&v=1" }
        Log.w("T") { "{\"refresh_token\":\"1//SECRETREFRESH\"}" }
        Log.e("T") { "cookie=SID=SECRETCOOKIE" }
        assertEquals(4, entries.size)
        entries.forEach { entry ->
            assertFalse("SECRET" in entry.message, entry.message)
            assertTrue(Redactor.MASK in entry.message, entry.message)
        }
    }

    @Test
    fun ac3ThrowableMessagesAndCausesAreRedacted() {
        val cause = IllegalStateException("token in url https://a.b/?access_token=SECRETCAUSE")
        val error = RuntimeException("request failed: Authorization: Bearer SECRETTOP", cause)
        Log.e("T", error) { "failed" }
        val logged = assertNotNull(entries.single().throwable)
        val rendered = logged.stackTraceToString()
        assertFalse("SECRET" in rendered, rendered)
        assertTrue("java.lang.RuntimeException" in rendered, rendered)
        assertTrue("java.lang.IllegalStateException" in rendered, rendered)
    }
}
