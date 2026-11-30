@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.security.getString
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.api.LinkCodeState
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LoggingTest {
    /**
     * AC-62: a full scripted session at verbose level (start, DIAL launch, link code, connect, approve, commands,
     * relayed membership messages and the re-bind they cause (PR-R2), reset) leaks no identifier into any log record.
     */
    @Test
    fun ac62ScriptedSessionLogsNoIdentifiers() = runTest {
        val storage = InMemorySecureStorage()
        val discovery = FakeDiscovery()
        val env = RemoteEnv(this, storage = storage, discovery = discovery)
        env.server.issuedLinkCode = "987123456012"
        withRemote(env) {
            Log.minLevel = LogLevel.Verbose
            val pairingCode = "PAIRCODE-SYNTH-77"
            checkNotNull(discovery.launch)(pairingCode)
            remote.linkCodes().filterIsInstance<LinkCodeState.Code>().first()
            server.connectRemote("DEVICEIDSECRET1", "Secret Name Phone")
            settle()
            remote.approve(requests.single().id)
            server.sendCommand(
                "setPlaylist",
                mapOf("videoId" to "dQw4w9WgXcQ", "ctt" to "CTTVALUESECRET", "currentTime" to "1"),
            )
            server.sendCommand("bogus", mapOf("x" to "DEVICEIDSECRET1"))
            server.sendCommand("remoteDisconnected", mapOf("id" to "DEVICEIDSECRET1", "name" to "Secret Name Phone"))
            server.sendCommand("loungeStatus", mapOf("devices" to "[{\"id\":\"DEVICEIDSECRET2\"}]"))
            advance(LoungeChannel.REBIND_COOLDOWN * 2)
            server.sendRaw("garbage\n")
            advance(5.seconds)
            server.expireToken()
            advance(5.seconds)
            remote.resetPairing()
            advance(5.seconds)
            val screenId = assertNotNull(storage.getString(RemoteStore.SCREEN_ID))
            val secrets = listOf(
                screenId,
                "synthscreen1",
                "AGdO5pSYNTHETIC",
                "SIDSYNTH",
                "GSESSIONSYNTH",
                pairingCode,
                "987123456012",
                "DEVICEIDSECRET1",
                "DEVICEIDSECRET2",
                "Secret Name",
                "CTTVALUESECRET",
                storage.getString(RemoteStore.DEVICE_ID)!!,
            )
            val ipv4 = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
            assertTrue(logs.entries.isNotEmpty())
            logs.entries.forEach { entry ->
                val text = entry.message + " " + entry.throwable?.toString()
                secrets.forEach { assertTrue(it !in text, "'$it' leaked: $text") }
                assertTrue(!ipv4.containsMatchIn(text), "IPv4 leaked: $text")
            }
        }
    }
}
