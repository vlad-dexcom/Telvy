package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.delay
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.PoTokenClient
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.PoTokenResult
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PoTokenBridgeTest : LogCheckingTest() {
    private val id = NewPipeData.VIDEO_ID

    @Test
    fun ac30SuccessReachesNewPipeAsItsPoTokenResult() {
        val provider = FakePoTokenProvider()
        val bridge = PoTokenBridge(provider, 1.seconds)
        val result = assertNotNull(bridge.getWebClientPoToken(id))
        assertEquals(TestTokens.VISITOR_DATA, result.visitorData)
        assertEquals(TestTokens.PLAYER_TOKEN, result.playerRequestPoToken)
        assertEquals(TestTokens.STREAMING_TOKEN, result.streamingDataPoToken)
        assertEquals(listOf(PoTokenClient.Web), provider.clients)
        assertEquals(Instant.fromEpochSeconds(4_000_000_000), bridge.takeExpiry(VideoId(id)))
        assertNull(bridge.takeExpiry(VideoId(id)))
    }

    @Test
    fun ac30FailuresThrowingAndSlowProvidersYieldNull() {
        val failing = FakePoTokenProvider { AppResult.Failure(AppError.Unknown("PoToken unavailable")) }
        assertNull(PoTokenBridge(failing, 1.seconds).getWebClientPoToken(id))
        assertEquals(1, failing.calls.get())
        val throwing = object : PoTokenProvider {
            override suspend fun poToken(videoId: VideoId, client: PoTokenClient): AppResult<PoTokenResult> =
                error("provider crashed")

            override suspend fun invalidate() = Unit
        }
        assertNull(PoTokenBridge(throwing, 1.seconds).getWebClientPoToken(id))
        val slow = object : PoTokenProvider {
            override suspend fun poToken(videoId: VideoId, client: PoTokenClient): AppResult<PoTokenResult> {
                delay(10.seconds)
                return AppResult.Success(TestTokens.result())
            }

            override suspend fun invalidate() = Unit
        }
        val started = System.nanoTime()
        assertNull(PoTokenBridge(slow, 200.milliseconds).getWebClientPoToken(id))
        assertTrue((System.nanoTime() - started) < 5.seconds.inWholeNanoseconds)
        assertTrue(logs.entries.any { "PoToken" in it.message })
    }

    @Test
    fun ac30InterruptionIsPropagatedNotTurnedIntoNull() {
        val slow = FakePoTokenProvider {
            Thread.sleep(10_000)
            AppResult.Success(TestTokens.result())
        }
        val outcome = java.util.concurrent.atomic.AtomicReference<Any?>()
        val thread = Thread {
            outcome.set(runCatching { PoTokenBridge(slow, 30.seconds).getWebClientPoToken(id) }.exceptionOrNull())
            outcome.set(outcome.get() to Thread.currentThread().isInterrupted)
        }
        thread.start()
        Thread.sleep(300)
        thread.interrupt()
        thread.join(5_000)
        val (error, stillInterrupted) = outcome.get() as Pair<*, *>
        assertTrue(error is InterruptedException, "$error")
        assertEquals(true, stillInterrupted)
    }

    @Test
    fun ac30InvalidVideoIdNeverReachesTheProvider() {
        val provider = FakePoTokenProvider()
        val bridge = PoTokenBridge(provider, 1.seconds)
        listOf("", "short", "dQw4w9WgXcQ&x=1", "../../etc/pass").forEach { assertNull(bridge.getWebClientPoToken(it)) }
        assertEquals(0, provider.calls.get())
    }

    @Test
    fun ac30FactoryInstallsTheBridgeWithTheGivenProvider() {
        val provider = FakePoTokenProvider()
        FixtureSupport.source("video-missing", poTokenProvider = provider)
        val bridge = assertNotNull(NewPipeYouTubeSourceFactory.installedPoTokenBridge)
        assertNotNull(bridge.getWebClientPoToken(id))
        assertEquals(1, provider.calls.get())
        FixtureSupport.source("video-missing")
        assertNull(assertNotNull(NewPipeYouTubeSourceFactory.installedPoTokenBridge).getWebClientPoToken(id))
        assertSame(UnavailablePoTokenProvider, UnavailablePoTokenProvider)
    }
}
