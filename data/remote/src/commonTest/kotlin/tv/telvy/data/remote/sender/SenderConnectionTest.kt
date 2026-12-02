@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.getString
import tv.telvy.data.remote.Validation
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.LostReason
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.sender.SenderEnv.Companion.CODE
import tv.telvy.data.remote.sender.SenderEnv.Companion.SCREEN_ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SenderConnectionTest {
    @Test
    fun senderAcS1CodeWithSpacesSendsExactlyOneGetScreen() = runTest {
        withSender {
            screen()
            assertEquals(SenderResult.Ok, sender.connectWithCode("123 456 789 012"))
            val requests = requests("pairing/get_screen")
            assertEquals(1, requests.size)
            assertEquals(mapOf("pairing_code" to CODE), requests.single().form)
        }
    }

    @Test
    fun senderAcS1InvalidCodesSendNothing() = runTest {
        withSender {
            listOf("12345678901", "1234567890123", "12345678901a", "", "１２３４５６７８９０１２").forEach {
                assertEquals(SenderResult.Failed(SenderError.InvalidCode), sender.connectWithCode(it))
            }
            assertTrue(server.remoteRequests.isEmpty())
        }
    }

    @Test
    fun senderAcS1CodeAttemptsAreRateLimited() = runTest {
        withSender {
            assertEquals(SenderResult.Failed(SenderError.CodeNotFound), sender.connectWithCode(CODE))
            assertEquals(SenderResult.Failed(SenderError.RateLimited), sender.connectWithCode(CODE))
            assertEquals(1, requests("pairing/get_screen").size)
            repeat(9) {
                advance(3.seconds)
                assertEquals(SenderResult.Failed(SenderError.CodeNotFound), sender.connectWithCode(CODE))
            }
            advance(3.seconds)
            // 10 per 10 min.
            assertEquals(SenderResult.Failed(SenderError.RateLimited), sender.connectWithCode(CODE))
            assertEquals(10, requests("pairing/get_screen").size)
            advance(10.minutes)
            assertEquals(SenderResult.Failed(SenderError.CodeNotFound), sender.connectWithCode(CODE))
        }
    }

    @Test
    fun senderAcS2InvalidScreenIsRejectedAndNothingStored() = runTest {
        withSender {
            screen(screenId = "bad id!")
            assertEquals(SenderResult.Failed(SenderError.Protocol), sender.connectWithCode(CODE))
            advance(3.seconds)
            server.tokenOverride = "short"
            screen()
            assertEquals(SenderResult.Failed(SenderError.Protocol), sender.connectWithCode(CODE))
            assertEquals(SenderState.Idle, state)
            assertEquals(null, storage.getString(SenderStore.KEY))
            assertTrue(requests("bc/bind").isEmpty())
        }
    }

    @Test
    fun senderAcS2NameIsSanitizedAnd404IsCodeNotFound() = runTest {
        withSender {
            assertEquals(SenderResult.Failed(SenderError.CodeNotFound), sender.connectWithCode(CODE))
            advance(3.seconds)
            screen(name = "Living\u202Eroom\u0007 TV")
            assertEquals(SenderResult.Ok, sender.connectWithCode(CODE))
            assertEquals("Livingroom TV", connected.screen.name)
            assertEquals("Livingroom TV", sender.savedScreens.value.single().name)
        }
    }

    @Test
    fun senderAcS3BindIsRemoteControlWithoutAccountData() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            val bind = requests("bc/bind").first()
            assertEquals("REMOTE_CONTROL", bind.query["device"])
            assertEquals("Telvy (Android)", bind.query["name"])
            val id = bind.query["id"].orEmpty()
            assertEquals(22, id.length)
            assertTrue(Validation.isDeviceId(id))
            assertTrue(bind.query["loungeIdToken"].orEmpty().startsWith("AGdO5pSYNTHETICREMOTETOKEN"))
            server.remoteRequests.forEach { request ->
                val keys = request.query.keys + request.form.keys
                listOf("deviceContext", "magnaKey", "ctt", "os_name").forEach { assertFalse(it in keys, it) }
            }
            assertIs<SenderState.Connected>(state)
            assertEquals(ApprovalState.WaitingForTv, connected.approval)
        }
    }

    @Test
    fun senderAcS4DeviceIdsArePerScreenAndRenewedAfterForget() = runTest {
        withSender {
            screen(code = "111111111111", screenId = "synthscreenTVONE00001")
            screen(code = "222222222222", screenId = "synthscreenTVTWO00002")
            sender.connectWithCode("111111111111")
            advance(3.seconds)
            sender.connectWithCode("222222222222")
            val ids = requests("bc/bind").map { it.query["id"] }.distinct()
            assertEquals(2, ids.size)
            val first = sender.savedScreens.value.last().id
            sender.forget(first)
            advance(3.seconds)
            sender.connectWithCode("111111111111")
            val relinked = requests("bc/bind").last().query["id"]
            assertTrue(relinked !in ids, "a forgotten TV gets a new device ID")
        }
    }

    @Test
    fun senderAcS5ReconnectUsesStoredScreenAndRefreshesNearExpiry() = runTest {
        withSender {
            server.tokenLifetime = 2.hours
            screen()
            sender.connectWithCode(CODE)
            val id = sender.savedScreens.value.single().id
            sender.disconnect()
            assertEquals(0, requests("pairing/get_lounge_token_batch").size)
            advance(70.minutes)
            server.tokenLifetime = (14 * 24).hours
            assertEquals(SenderResult.Ok, sender.connect(id))
            assertEquals(1, requests("pairing/get_screen").size)
            assertEquals(1, requests("pairing/get_lounge_token_batch").size)
            assertEquals(SCREEN_ID, requests("pairing/get_lounge_token_batch").single().form["screen_ids"])
            val stored = storage.getString(SenderStore.KEY).orEmpty()
            val newToken = requests("bc/bind").last().query["loungeIdToken"].orEmpty()
            assertTrue(newToken in stored, "the new token is stored")
        }
    }

    @Test
    fun senderAcS5UnauthorizedBindRefreshesTokenOnce() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            server.expireToken()
            server.endRemotePolls()
            settle()
            advance(5.seconds)
            assertEquals(1, requests("pairing/get_lounge_token_batch").size)
            assertIs<SenderState.Connected>(state)
        }
    }

    @Test
    fun senderAcS6UnknownSidRebindsWithTheSameToken() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            val token = requests("bc/bind").first().query["loungeIdToken"]
            server.expireRemoteSessions()
            advance(3.seconds)
            val opens = requests("bc/bind").filter { it.method == "POST" && it.query["SID"] == null }
            assertEquals(2, opens.size)
            assertEquals(token, opens.last().query["loungeIdToken"])
            assertEquals(0, requests("pairing/get_lounge_token_batch").size)
            assertIs<SenderState.Connected>(state)
        }
    }

    @Test
    fun senderAcS6BackoffAndFiveProtocolErrorsAreLost() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            val opens = { requests("bc/bind").count { it.method == "POST" && it.query["SID"] == null } }
            server.failNextRemote(500, times = 3)
            server.endRemotePolls()
            settle()
            // The next poll fails (500); then backoff ~1 s, ~2 s, ~4 s (± 20 %) with two more 500s.
            assertIs<SenderState.Reconnecting>(state)
            advance(0.7.seconds)
            assertEquals(1, opens())
            advance(0.6.seconds) // 1.3 s
            assertEquals(2, opens())
            advance(1.0.seconds) // 2.3 s
            assertEquals(2, opens())
            advance(1.4.seconds) // 3.7 s
            assertEquals(3, opens())
            advance(1.8.seconds) // 5.5 s
            assertEquals(3, opens())
            advance(3.0.seconds) // 8.5 s
            assertEquals(4, opens())
            assertIs<SenderState.Connected>(state)
            repeat(5) {
                server.sendRawToRemotes("x\n")
                advance(70.seconds)
            }
            assertEquals(LostReason.Protocol, (state as SenderState.Lost).reason)
        }
    }

    @Test
    fun senderAcS7RevokedLinkIsLostWithoutRepairing() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            server.revokeScreen(SCREEN_ID)
            advance(5.seconds)
            assertEquals(LostReason.LinkRevoked, (state as SenderState.Lost).reason)
            advance(30.minutes)
            assertEquals(1, requests("pairing/get_screen").size)
            assertEquals(1, requests("pairing/get_lounge_token_batch").size)
        }
    }

    @Test
    fun senderAcS7OfflineForTenMinutesIsLost() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            server.setScreenOnline(false)
            settle()
            assertFalse(connected.screenOnline)
            advance(9.minutes)
            assertIs<SenderState.Connected>(state)
            advance(2.minutes)
            assertEquals(LostReason.ScreenOffline, (state as SenderState.Lost).reason)
            val availability = requests("pairing/get_screen_availability").size
            assertTrue(availability in 20..24, "every 30 s: $availability")
            advance(30.minutes)
            assertEquals(1, requests("pairing/get_screen").size)
            assertEquals(availability, requests("pairing/get_screen_availability").size)
        }
    }

    /**
     * AC-S7 / AC-S17 as the real Lounge behaves after a Deny: the screen leaves the lounge (`screenOnline = false`),
     * but `get_screen_availability` keeps answering `online` for the rotated screen ID; 10 min → Lost.
     */
    @Test
    fun senderAcS7ScreenGoneWhileAvailabilityStaysOnlineIsLost() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            server.screenSend("loungeScreenDisconnected", emptyMap())
            settle()
            assertFalse(connected.screenOnline)
            advance(9.minutes)
            assertIs<SenderState.Connected>(state)
            assertTrue(requests("pairing/get_screen_availability").isNotEmpty())
            advance(2.minutes)
            assertEquals(LostReason.ScreenOffline, (state as SenderState.Lost).reason)
            assertEquals(1, requests("pairing/get_screen").size)
        }
    }

    /** NoResponse alone (the screen still in the lounge) never ends the connection and polls nothing. */
    @Test
    fun senderAcS18NoResponseStaysConnectedWithoutAvailabilityPolling() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            advance(30.minutes)
            assertEquals(ApprovalState.NoResponse, connected.approval)
            assertTrue(requests("pairing/get_screen_availability").isEmpty())
        }
    }

    @Test
    fun senderAcS8KeepAliveCancelsPollAndReconnectsRememberedTv() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            assertEquals(1, server.openRemotePolls)
            val before = server.remoteRequests.size
            keepAlive.active.value = false
            advance(2.seconds)
            assertEquals(0, server.openRemotePolls)
            assertEquals(SenderState.Idle, state)
            assertFalse(server.remoteRequests.drop(before).any { it.form["TYPE"] == "terminate" })
            keepAlive.active.value = true
            advance(2.seconds)
            assertIs<SenderState.Connected>(state)
            assertEquals(1, requests("pairing/get_screen").size)
            assertEquals(1, server.openRemotePolls)
        }
    }

    @Test
    fun senderAcS8SessionOnlyConnectionDoesNotComeBack() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE, remember = false)
            keepAlive.active.value = false
            advance(2.seconds)
            keepAlive.active.value = true
            advance(10.seconds)
            assertEquals(SenderState.Idle, state)
            assertEquals(1, requests("bc/bind").count { it.query["SID"] == null })
        }
    }

    @Test
    fun senderAcS3DisconnectTerminatesAndKeepsTheTvRemembered() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            sender.disconnect()
            val before = server.remoteRequests.size
            settle()
            val terminate = server.remoteRequests.last()
            assertEquals(before, server.remoteRequests.size, "nothing after the terminate")
            assertEquals("terminate", terminate.form["TYPE"])
            assertEquals("MDX_SESSION_DISCONNECT_REASON_DISCONNECTED_BY_USER", terminate.form["clientDisconnectReason"])
            assertEquals(SenderState.Idle, state)
            assertEquals(1, sender.savedScreens.value.size)
            assertNotEquals(0, server.remoteRequests.size)
        }
    }
}
