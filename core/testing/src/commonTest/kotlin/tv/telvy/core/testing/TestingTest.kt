package tv.telvy.core.testing

import app.cash.turbine.test
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import tv.telvy.core.common.LogLevel
import tv.telvy.core.security.SecureStorageUnavailableException
import tv.telvy.core.security.getString
import tv.telvy.core.security.putString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TestingTest {
    @Test
    fun ac29_inMemorySecureStorageRoundTripsAndCopies() = runTest {
        val storage = InMemorySecureStorage()
        assertTrue(storage.isAvailable())
        assertNull(storage.get("k"))
        val bytes = byteArrayOf(1, 2, 3)
        storage.put("k", bytes)
        bytes[0] = 9
        assertContentEquals(byteArrayOf(1, 2, 3), storage.get("k"))
        storage.get("k")!![1] = 9
        assertContentEquals(byteArrayOf(1, 2, 3), storage.get("k"))
        storage.putString("s", "value")
        assertEquals("value", storage.getString("s"))
        storage.remove("k")
        assertNull(storage.get("k"))
    }

    @Test
    fun ac29_unavailableSecureStorageAlwaysRefuses() = runTest {
        val storage = UnavailableSecureStorage()
        assertFalse(storage.isAvailable())
        assertFailsWith<SecureStorageUnavailableException> { storage.put("k", byteArrayOf(1)) }
        assertFailsWith<SecureStorageUnavailableException> { storage.get("k") }
        assertFailsWith<SecureStorageUnavailableException> { storage.remove("k") }
    }

    @Test
    fun ac29_fakeClockReturnsSetTimeAndAdvances() {
        val clock = FakeClock()
        assertEquals(Instant.fromEpochMilliseconds(0), clock.now())
        clock.advanceBy(90.seconds)
        assertEquals(Instant.fromEpochMilliseconds(90_000), clock.now())
        clock.now = Instant.fromEpochMilliseconds(5)
        assertEquals(Instant.fromEpochMilliseconds(5), clock.now())
    }

    @Test
    fun ac29_testDispatcherProviderUsesVirtualTimeOnAllDispatchers() = runTest {
        val provider = TestDispatcherProvider(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        assertTrue(provider.main === provider.dispatcher)
        assertTrue(provider.io === provider.dispatcher)
        assertTrue(provider.default === provider.dispatcher)
        var done = false
        launch(provider.io) {
            delay(10.minutes)
            done = true
        }
        testScheduler.runCurrent()
        assertFalse(done, "virtual time has not advanced yet")
        testScheduler.advanceUntilIdle()
        assertTrue(done)
        withContext(provider.default) { delay(1.seconds) }
    }

    @Test
    fun recordingLogSinkAndTurbineAreExposed() = runTest {
        val sink = RecordingLogSink()
        sink.write(LogLevel.Warn, "T", "message", null)
        assertEquals(listOf(RecordingLogSink.Entry(LogLevel.Warn, "T", "message", null)), sink.entries)
        flow { emit(Fixtures.video.id) }.test {
            assertEquals("dQw4w9WgXcQ", awaitItem().value)
            awaitComplete()
        }
        assertEquals(Fixtures.channel.id, Fixtures.video.channel.id)
        assertEquals("account-1", Fixtures.account.id)
        assertEquals(Fixtures.channel.id, Fixtures.playlist.owner?.id)
    }
}
