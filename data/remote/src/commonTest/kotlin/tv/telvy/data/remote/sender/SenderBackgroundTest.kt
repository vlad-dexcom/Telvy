@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.sender.SenderEnv.Companion.CODE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** remote-sender AC-S63: background commands (notification, lock screen) while the channel is not bound. */
class SenderBackgroundTest {
    private fun SenderEnv.opens(): Int = requests("bc/bind").count { it.method == "POST" && it.query["SID"] == null }

    /** Two failed rebinds: the next attempt is ~4 s (± 20 %) away. */
    private fun SenderEnv.reconnectingWithLongBackoff() {
        server.failNextRemote(500, times = 3)
        server.endRemotePolls()
        settle()
        advance(4.seconds)
        assertEquals(3, opens())
        assertIs<SenderState.Reconnecting>(state)
    }

    @Test
    fun senderAcS63CommandWhileUnboundReconnectsAtOnceAndIsSentAfterIt() = runTest {
        withSender {
            connectActive()
            reconnectingWithLongBackoff()
            val result = async { sender.sendFromBackground(SenderCommand.Pause) }
            settle()
            assertEquals(4, opens(), "rebinds without waiting for the backoff")
            assertEquals(ApprovalState.WaitingForTv, connected.approval)
            assertTrue(sent("pause").isEmpty(), "not before the TV reports state again")
            advance(1.seconds)
            tvState()
            assertEquals(SenderResult.Ok, result.await())
            assertEquals(1, sent("pause").size)
        }
    }

    @Test
    fun senderAcS63OnlyTheLatestCommandPerKindIsKept() = runTest {
        withSender {
            connectActive()
            reconnectingWithLongBackoff()
            val first = async { sender.sendFromBackground(SenderCommand.Play) }
            val second = async { sender.sendFromBackground(SenderCommand.Pause) }
            settle()
            tvState()
            assertEquals(SenderResult.Ok, first.await())
            assertEquals(SenderResult.Ok, second.await())
            assertTrue(sent("play").isEmpty())
            assertEquals(1, sent("pause").size)
        }
    }

    @Test
    fun senderAcS63FailedReconnectDropsTheCommand() = runTest {
        withSender {
            connectActive()
            reconnectingWithLongBackoff()
            server.failNextRemote(500, times = 3)
            val result = async { sender.sendFromBackground(SenderCommand.SeekBy(10.seconds)) }
            advance(11.seconds)
            assertEquals(SenderResult.Failed(SenderError.Network), result.await())
            advance(60.seconds)
            tvState()
            assertIs<SenderState.Connected>(state)
            assertTrue(sent("seekTo").isEmpty(), "dropped, not sent after a later reconnect")
        }
    }

    @Test
    fun senderAcS63FailedPostOnAStaleChannelRebindsAndSends() = runTest {
        withSender {
            connectActive()
            server.failNextRemote(500)
            val result = async { sender.sendFromBackground(SenderCommand.Pause) }
            settle()
            assertEquals(2, opens(), "the stale bind session is replaced at once")
            tvState()
            assertEquals(SenderResult.Ok, result.await())
            assertEquals(1, sent("pause").size)
        }
    }

    @Test
    fun senderAcS63BoundButWaitingForTvSendsNothing() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            settle()
            assertEquals(ApprovalState.WaitingForTv, connected.approval)
            assertEquals(SenderResult.Failed(SenderError.NotConnected), sender.sendFromBackground(SenderCommand.Play))
            assertEquals(1, opens())
            assertTrue(sent("play").isEmpty())
        }
    }
}
