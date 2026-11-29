package tv.telvy.core.crash

import java.lang.Thread.UncaughtExceptionHandler
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RedactingUncaughtExceptionHandlerTest {
    private var original: UncaughtExceptionHandler? = null
    private val received = mutableListOf<Throwable>()
    private val previous = UncaughtExceptionHandler { _, e -> received += e }

    @BeforeTest
    fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }

    @AfterTest
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
    }

    /** AC-3: an uncaught exception on a real thread reaches the previous handler sanitized. */
    @Test
    fun ac3PreviousHandlerReceivesSanitizedThrowable() {
        installRedactingUncaughtExceptionHandler()
        Thread { throw IllegalStateException("GET /x?access_token=abc failed") }.apply {
            start()
            join()
        }

        val throwable = received.single()
        assertFalse("abc" in throwable.message!!)
        assertTrue(throwable.message!!.startsWith("java.lang.IllegalStateException: "))
    }

    /** AC-3: installing twice wraps only once; the chain is redacting → previous (order checked). */
    @Test
    fun ac3InstallTwiceWrapsOnceInOrder() {
        installRedactingUncaughtExceptionHandler()
        val installed = Thread.getDefaultUncaughtExceptionHandler()
        installRedactingUncaughtExceptionHandler()
        assertSame(installed, Thread.getDefaultUncaughtExceptionHandler())
        val handler = assertIs<RedactingUncaughtExceptionHandler>(installed)
        assertSame(previous, handler.previous)

        handler.uncaughtException(Thread.currentThread(), RuntimeException("token access_token=abc"))
        assertEquals(1, received.size)
    }
}
