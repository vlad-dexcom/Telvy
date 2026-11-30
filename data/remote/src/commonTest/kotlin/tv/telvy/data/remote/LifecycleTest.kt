@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.getString
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.UnavailableSecureStorage
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.UnavailableReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LifecycleTest {
    @Test
    fun ac2DefaultSettingsAreDisabledWithoutAnyRequest() = runTest {
        val env = RemoteEnv(this)
        env.settings.values.value = emptyMap()
        withRemote(env) {
            assertEquals(RemoteControlState.Disabled, state)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun ac3UnavailableSecureStorageSendsNothing() = runTest {
        withRemote(RemoteEnv(this, storage = UnavailableSecureStorage())) {
            assertEquals(RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable), state)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun ac4NonReceiverIsUnavailable() = runTest {
        withRemote(RemoteEnv(this, isReceiver = false)) {
            assertEquals(RemoteControlState.Unavailable(UnavailableReason.NotAReceiver), state)
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun ac5FirstStartCreatesIdentityInSecureStorageOnly() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            assertEquals(
                listOf("pairing/generate_screen_id", "pairing/get_lounge_token_batch", "bc/bind"),
                paths().take(3),
            )
            assertEquals("POST", server.requests[2].method)
            assertTrue(server.requests.drop(3).any { it.path == "bc/bind" && it.method == "GET" })
            assertEquals(LoungeStatus.Connected, running.lounge)
            val screenId = assertNotNull(storage.getString(RemoteStore.SCREEN_ID))
            assertEquals(server.requests[1].form["screen_ids"], screenId)
            val token = assertNotNull(storage.getString(RemoteStore.TOKEN))
            assertTrue(server.requests[2].query["loungeIdToken"].orEmpty() in token)
            assertNotNull(storage.getString(RemoteStore.DEVICE_ID))
            // Nothing of this is written to non-secret settings (DataStore); :data:remote has no database dependency.
            assertTrue(settings.written.isEmpty())
        }
    }

    @Test
    fun ac6SecondStartReusesScreenIdAndRefreshesTokenOnlyWhenNeeded() = runTest {
        val storage = InMemorySecureStorage()
        val env = RemoteEnv(this, storage = storage)
        withRemote(env) { assertEquals(1, count("pairing/generate_screen_id")) }
        val second = RemoteEnv(this, storage = storage)
        withRemote(second) {
            assertEquals(0, count("pairing/generate_screen_id"))
            assertEquals(0, count("pairing/get_lounge_token_batch"))
            assertEquals(LoungeStatus.Connected, running.lounge)
        }
        // Within 1 h of expiration: exactly one refresh, and the new token is stored.
        advanceTimeBy(14.days - 30.minutes)
        withRemote(RemoteEnv(this, storage = storage)) {
            assertEquals(1, count("pairing/get_lounge_token_batch"))
            val stored = assertNotNull(storage.getString(RemoteStore.TOKEN))
            assertTrue(server.requests.last { it.path == "bc/bind" }.query["loungeIdToken"].orEmpty() in stored)
        }
    }

    @Test
    fun ac6BindUnauthorizedTriggersExactlyOneTokenRefresh() = runTest {
        withRemote {
            val before = count("pairing/get_lounge_token_batch")
            server.expireToken()
            advance(5.seconds)
            assertEquals(before + 1, count("pairing/get_lounge_token_batch"))
            assertEquals(LoungeStatus.Connected, running.lounge)
        }
    }

    @Test
    fun ac7InvalidScreenIdOrTokenIsNotStoredAndOffline() = runTest {
        val storage = InMemorySecureStorage()
        val env = RemoteEnv(this, storage = storage)
        env.server.screenIdOverride = "bad id!"
        withRemote(env) {
            assertEquals(LoungeStatus.Offline, running.lounge)
            assertNull(storage.getString(RemoteStore.SCREEN_ID))
        }
        val env2 = RemoteEnv(this, storage = storage)
        env2.server.tokenOverride = "short"
        withRemote(env2) {
            assertEquals(LoungeStatus.Offline, running.lounge)
            assertNull(storage.getString(RemoteStore.TOKEN))
        }
    }

    @Test
    fun ac8BackgroundOrSettingOffStopsEverythingWithinTwoSeconds() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            assertEquals(1, server.openPolls)
            visibility.isForeground.value = false
            advance(2.seconds)
            assertEquals(RemoteControlState.Paused, state)
            assertEquals(0, server.openPolls)
            visibility.isForeground.value = true
            advance(2.seconds)
            assertEquals(1, server.openPolls)
            settings.values.value = settings.values.value + (AppSettings.RemoteControlEnabled to false)
            advance(2.seconds)
            assertEquals(RemoteControlState.Disabled, state)
            assertEquals(0, server.openPolls)
            assertNotNull(storage.getString(RemoteStore.SCREEN_ID))
        }
    }

    @Test
    fun ac9ResetPairingRemovesEverythingAndCreatesANewIdentity() = runTest {
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage)) {
            val firstScreen = storage.getString(RemoteStore.SCREEN_ID)
            val firstUdn = storage.getString(RemoteStore.DIAL_UDN)
            remote.resetPairing()
            settle()
            listOf(RemoteStore.APPROVED, RemoteStore.DENIED).forEach { assertNull(storage.get(it), it) }
            // The restart advertises a new DIAL UDN.
            assertTrue(firstUdn != storage.getString(RemoteStore.DIAL_UDN))
            assertEquals(2, count("pairing/generate_screen_id"))
            val secondScreen = assertNotNull(storage.getString(RemoteStore.SCREEN_ID))
            assertTrue(firstScreen != secondScreen)
        }
        // Not running: the keys are removed and the next start generates a new screen ID.
        val stopped = RemoteEnv(this, storage = storage, enabled = false)
        withRemote(stopped) {
            remote.resetPairing()
            listOf(RemoteStore.SCREEN_ID, RemoteStore.TOKEN, RemoteStore.APPROVED, RemoteStore.DIAL_UDN).forEach {
                assertNull(storage.get(it), it)
            }
        }
    }
}
