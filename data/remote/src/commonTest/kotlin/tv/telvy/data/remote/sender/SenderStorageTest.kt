@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.security.getString
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.UnavailableSecureStorage
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.post
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.data.remote.LoungeHostException
import tv.telvy.data.remote.LoungeHostGuard
import tv.telvy.data.remote.createLoungeHttpClient
import tv.telvy.data.remote.sender.SenderEnv.Companion.CODE
import tv.telvy.data.remote.sender.SenderEnv.Companion.SCREEN_ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Records every key written, so tests can prove nothing but [SenderStore.KEY] is stored. */
class KeyRecordingStorage(private val delegate: SecureStorage = InMemorySecureStorage()) : SecureStorage by delegate {
    val keys = mutableSetOf<String>()

    override suspend fun put(key: String, value: ByteArray) {
        keys += key
        delegate.put(key, value)
    }
}

class SenderStorageTest {
    private fun code(i: Int) = (100_000_000_000L + i).toString()

    private fun screenId(i: Int) = "synthscreenNUMBER${i.toString().padStart(4, '0')}"

    @Test
    fun senderAcS23SecretsOnlyUnderOneSecureStorageKeyCappedAtEightTvs() = runTest {
        val storage = KeyRecordingStorage()
        withSender(SenderEnv(this, storage = storage)) {
            repeat(10) { i ->
                screen(code = code(i), screenId = screenId(i), name = "TV $i " + "x".repeat(30))
                assertEquals(SenderResult.Ok, sender.connectWithCode(code(i)))
                advance(5.seconds)
            }
            assertEquals(setOf(SenderStore.KEY), storage.keys)
            val text = checkNotNull(storage.getString(SenderStore.KEY))
            assertTrue(text.encodeToByteArray().size <= SenderStore.MAX_BYTES)
            val entries = Json.parseToJsonElement(text).jsonArray
            assertEquals(RemoteSender.MAX_SAVED_SCREENS, entries.size)
            assertFalse(screenId(0) in text, "oldest dropped")
            assertFalse(screenId(1) in text, "oldest dropped")
            assertTrue(screenId(9) in text)
            val saved = sender.savedScreens.value
            assertEquals(8, saved.size)
            assertEquals(saved.sortedByDescending { it.lastUsed }, saved, "most recent first")
            assertTrue(saved.first().name.startsWith("TV 9"))
            // The secrets are not in any public value.
            assertFalse(screenId(9) in saved.toString() + state.toString())
        }
    }

    @Test
    fun senderAcS23ValueStaysWithin8KiB() = runTest {
        val store = SenderStore(InMemorySecureStorage())
        val big = (0 until 8).map { i ->
            StoredScreen(
                localId = "A".repeat(21) + i,
                screenId = screenId(i),
                name = "n",
                kind = tv.telvy.data.remote.api.sender.ScreenKind.Unknown,
                deviceId = "D".repeat(22),
                loungeToken = "T".repeat(1000),
                expiration = 1,
                lastUsed = i.toLong(),
            )
        }
        val written = store.save(big)
        assertTrue(written.size < 8)
        assertEquals(big.sortedByDescending { it.lastUsed }.take(written.size), written)
        assertEquals(written, store.load())
    }

    @Test
    fun senderAcS24UnavailableSecureStorageIsSessionOnly() = runTest {
        val storage = UnavailableSecureStorage()
        withSender(SenderEnv(this, storage = storage)) {
            assertFalse(sender.canRemember.value)
            screen()
            assertEquals(SenderResult.Ok, sender.connectWithCode(CODE))
            assertEquals(null, connected.screen.id)
            tvState()
            assertEquals(ApprovalState.Active, connected.approval)
            assertEquals(SenderResult.Ok, sender.send(SenderCommand.Play))
            assertTrue(sender.savedScreens.value.isEmpty())
            start() // "restart"
            assertTrue(sender.savedScreens.value.isEmpty())
            assertEquals(SenderState.Idle, state)
        }
    }

    @Test
    fun senderAcS24FailedWriteLeavesTheConnectionSessionOnly() = runTest {
        val storage = object : SecureStorage by InMemorySecureStorage() {
            override suspend fun put(key: String, value: ByteArray): Unit = throw IllegalStateException("disk full")
        }
        withSender(SenderEnv(this, storage = storage)) {
            screen()
            assertEquals(SenderResult.Ok, sender.connectWithCode(CODE))
            assertEquals(null, connected.screen.id)
            assertTrue(sender.savedScreens.value.isEmpty())
        }
    }

    @Test
    fun senderAcS25ForgetRemovesTheEntryAndDisconnectsTheActiveTv() = runTest {
        val storage = InMemorySecureStorage()
        withSender(SenderEnv(this, storage = storage)) {
            screen()
            sender.connectWithCode(CODE)
            val id = sender.savedScreens.value.single().id
            val deviceId = requests("bc/bind").first().query["id"].orEmpty()
            assertTrue(deviceId in storage.getString(SenderStore.KEY).orEmpty())
            assertEquals(SenderResult.Ok, sender.forget(id))
            assertEquals(SenderState.Idle, state)
            assertEquals("terminate", server.remoteRequests.last().form["TYPE"])
            assertTrue(sender.savedScreens.value.isEmpty())
            val stored = storage.getString(SenderStore.KEY).orEmpty()
            assertFalse(deviceId in stored)
            assertFalse(SCREEN_ID in stored)
        }
    }

    @Test
    fun senderAcS26EveryRequestGoesToTheLoungeWithoutCredentials() = runTest {
        withSender {
            connectActive()
            sender.send(SenderCommand.Play)
            sender.disconnect()
            assertTrue(server.remoteRequests.isNotEmpty())
            server.remoteRequests.forEach { request ->
                assertTrue(request.url.startsWith("https://www.youtube.com/api/lounge/"), request.toString())
                val headers = request.headers.keys.map { it.lowercase() }
                assertFalse("authorization" in headers)
                assertFalse("cookie" in headers)
            }
        }
    }

    @Test
    fun senderAcS26HostGuardFailsOtherHostsBeforeTheEngine() = runTest {
        val env = SenderEnv(this)
        val client = createLoungeHttpClient(NetworkConfig(userAgent = "t", maxRetries = 0), env.server.remoteEngine)
        listOf(
            "http://www.youtube.com/api/lounge/pairing/get_screen",
            "https://example.com/api/lounge/bc/bind",
            "https://www.youtube.com/youtubei/v1/player",
        ).forEach { url ->
            val failure = runCatching { client.post(url) }.exceptionOrNull()
            assertTrue(failure is LoungeHostException || failure is CleartextRequestException, "$url: $failure")
        }
        assertTrue(env.server.remoteRequests.isEmpty())
        assertTrue(client.pluginOrNull(LoungeHostGuard) != null)
        assertEquals(null, client.pluginOrNull(HttpCookies))
    }
}
