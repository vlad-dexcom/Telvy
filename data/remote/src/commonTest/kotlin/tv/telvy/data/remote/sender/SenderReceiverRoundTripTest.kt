@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.RemoteEnv
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteQueue
import tv.telvy.data.remote.api.RemoteResult
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.LostReason
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** AC-S17: a Telvy sender against a real Telvy receiver ([tv.telvy.data.remote.DefaultRemoteControl]) on one Lounge. */
class SenderReceiverRoundTripTest {
    private val a = VideoId("dQw4w9WgXcQ")
    private val b = VideoId("9bZkp7q19f0")
    private val list = PlaylistId("PLsynthetic0123456789")

    private suspend fun TestScope.roundTrip(block: suspend (tv: RemoteEnv, phone: SenderEnv) -> Unit) {
        val tv = RemoteEnv(this)
        val phone = SenderEnv(this, receiver = tv)
        tv.start()
        phone.start()
        try {
            block(tv, phone)
        } finally {
            phone.stop()
            tv.stop()
            Log.minLevel = LogLevel.Warn
        }
    }

    /** The TV shows its link code; the phone pairs with it and the TV's prompt appears. */
    private suspend fun link(tv: RemoteEnv, phone: SenderEnv) {
        val code = tv.remote.linkCodes().filterIsInstance<LinkCodeState.Code>().first().digits
        assertEquals(SenderResult.Ok, phone.sender.connectWithCode(code.chunked(3).joinToString(" ")))
        tv.settle()
        phone.settle()
    }

    @Test
    fun senderAcS17CommandsArriveOnlyAfterTheTvApproves() = runTest {
        roundTrip { tv, phone ->
            link(tv, phone)
            val request = tv.requests.single()
            assertEquals("Telvy (Android)", request.device.name)
            phone.advance(10.seconds)
            tv.settle()
            // The receiver drops everything (incl. the phone's getNowPlaying) and reports no state while blocked.
            assertEquals(ApprovalState.WaitingForTv, phone.connected.approval)
            assertEquals(SenderResult.Failed(SenderError.NotConnected), phone.sender.send(SenderCommand.Play))
            assertTrue(tv.commands.isEmpty())

            assertEquals(RemoteResult.Ok, tv.remote.approve(request.id))
            tv.settle()
            phone.settle()
            assertEquals(ApprovalState.Active, phone.connected.approval)

            val sends = listOf(
                SenderCommand.PlayQueue(listOf(a, b), 1, list, 12.5.seconds) to
                    RemoteCommand.PlayQueue(checkNotNull(RemoteQueue.of(listOf(a, b), 1, list)), 12.5.seconds),
                SenderCommand.Play to RemoteCommand.Play,
                SenderCommand.Pause to RemoteCommand.Pause,
                SenderCommand.SeekTo(42.seconds) to RemoteCommand.SeekTo(42.seconds),
                SenderCommand.SetVolume(30, true) to RemoteCommand.SetVolume(30, true),
                SenderCommand.Next to RemoteCommand.Next,
                SenderCommand.Previous to RemoteCommand.Previous,
                SenderCommand.Stop to RemoteCommand.Stop,
            )
            sends.forEach { (command, expected) ->
                assertEquals(SenderResult.Ok, phone.sender.send(command), command.toString())
                phone.advance(1.seconds)
                tv.settle()
                assertEquals(expected, tv.commands.lastOrNull(), command.toString())
            }
            assertEquals(sends.map { it.second }, tv.commands)
        }
    }

    @Test
    fun senderAcS17DenyEndsInLostWithoutRepairing() = runTest {
        roundTrip { tv, phone ->
            link(tv, phone)
            assertEquals(RemoteResult.Ok, tv.remote.deny(tv.requests.single().id))
            tv.settle()
            phone.settle()
            assertFalse(phone.connected.screenOnline)
            phone.advance(11.minutes)
            tv.settle()
            assertEquals(LostReason.ScreenOffline, (phone.state as SenderState.Lost).reason)
            phone.advance(30.minutes)
            assertEquals(1, phone.requests("pairing/get_screen").size, "no automatic re-pairing")
            assertIs<SenderState.Lost>(phone.state)
            assertTrue(tv.commands.isEmpty())
        }
    }
}
