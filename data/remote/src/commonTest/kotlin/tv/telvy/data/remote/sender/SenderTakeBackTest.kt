@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvAfterTakeBack
import tv.telvy.data.remote.sender.SenderEnv.Companion.CODE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SenderTakeBackTest {
    private val video = VideoId("dQw4w9WgXcQ")
    private val list = PlaylistId("PLsynthetic0123456789")

    @Test
    fun senderAcS47TakeBackStopWaitsForFreshStateAndSendsOneStop() = runTest {
        withSender {
            connectActive() // playing at 10 s
            val before = server.remoteOutgoing.size
            val result = async { sender.takeBack(TvAfterTakeBack.Stop) }
            settle()
            assertEquals(listOf("getNowPlaying"), server.remoteOutgoing.drop(before).map { it.name })
            advance(500.milliseconds)
            tvState(time = "40.000") // fresh state after 0.5 s
            advance(1.seconds)
            assertEquals(TakeBackResult.Open(video, null, 40.seconds, tvUpdated = true), result.await())
            assertEquals(listOf("getNowPlaying", "stopVideo"), server.remoteOutgoing.drop(before).map { it.name })
        }
    }

    @Test
    fun senderAcS47LeavePausedUsesLastStatePlusElapsedTime() = runTest {
        withSender {
            connectActive() // playing at 10 s, reported at t0
            advance(3.seconds)
            val before = server.remoteOutgoing.size
            val result = async { sender.takeBack(TvAfterTakeBack.LeavePaused) }
            advance(2.5.seconds) // no answer within 2 s
            // 3 s before the call + 2 s waiting = 5 s of playing.
            assertEquals(TakeBackResult.Open(video, null, 15.seconds, tvUpdated = true), result.await())
            assertEquals(listOf("getNowPlaying", "pause"), server.remoteOutgoing.drop(before).map { it.name })
            assertIs<SenderState.Connected>(state)
        }
    }

    @Test
    fun senderAcS48PositionRulesAndPlaylistContext() = runTest {
        withSender {
            connectActive()
            sender.send(SenderCommand.PlayQueue(listOf(video), 0, list, Duration.ZERO))
            suspend fun take(time: String, duration: String, state: String): TakeBackResult {
                advance(1.seconds)
                tvState(time = time, duration = duration, state = state)
                val r = async { sender.takeBack(TvAfterTakeBack.LeavePaused) }
                advance(3.seconds)
                return r.await()
            }
            assertEquals(Duration.ZERO, (take("50.000", "100.000", "0") as TakeBackResult.Open).start, "Ended")
            assertEquals(Duration.ZERO, (take("96.000", "100.000", "2") as TakeBackResult.Open).start, "last 5 s")
            val open = take("30.000", "100.000", "2") as TakeBackResult.Open
            assertEquals(30.seconds, open.start)
            assertEquals(list, open.playlistId, "the TV's video is in the phone's queue")
            assertEquals(
                1234.seconds,
                (take("1234.000", "0.000", "1") as TakeBackResult.Open).start,
                "unknown duration"
            )
            advance(1.seconds)
            tvState(videoId = "9bZkp7q19f0", time = "5.000", state = "2")
            val other = async { sender.takeBack(TvAfterTakeBack.LeavePaused) }
            advance(3.seconds)
            assertEquals(null, (other.await() as TakeBackResult.Open).playlistId)
        }
    }

    @Test
    fun senderAcS48NothingSentWhenNotActiveOrIdle() = runTest {
        withSender {
            screen()
            sender.connectWithCode(CODE)
            val before = server.remoteOutgoing.size
            assertEquals(TakeBackResult.Failed(SenderError.NotConnected), sender.takeBack(TvAfterTakeBack.Stop))
            tvState(videoId = "", time = "0.000", duration = "0.000", state = "0")
            val sentBefore = server.remoteOutgoing.size
            assertEquals(TakeBackResult.Failed(SenderError.NothingPlaying), sender.takeBack(TvAfterTakeBack.Stop))
            tvState()
            server.screenSend("loungeScreenDisconnected", emptyMap())
            settle()
            assertEquals(TakeBackResult.Failed(SenderError.NotConnected), sender.takeBack(TvAfterTakeBack.Stop))
            assertEquals(sentBefore, server.remoteOutgoing.size)
            assertEquals(before, sentBefore)
        }
    }

    @Test
    fun senderAcS49FailedOrRateLimitedTvCommandStillOpens() = runTest {
        withSender {
            connectActive()
            val limited = async { sender.takeBack(TvAfterTakeBack.Stop) }
            advance(1900.milliseconds)
            repeat(15) { sender.send(SenderCommand.Play) } // empties the command bucket just before the stop
            advance(1.seconds)
            val first = limited.await() as TakeBackResult.Open
            assertEquals(false, first.tvUpdated)
            assertEquals(0, sent("stopVideo").size)
            advance(5.seconds)
            server.failNextRemote(500, times = 2)
            val failed = async { sender.takeBack(TvAfterTakeBack.Stop) }
            advance(3.seconds)
            assertEquals(false, (failed.await() as TakeBackResult.Open).tvUpdated)
            assertIs<SenderState.Connected>(state)
            assertEquals(video, first.videoId)
        }
    }
}
