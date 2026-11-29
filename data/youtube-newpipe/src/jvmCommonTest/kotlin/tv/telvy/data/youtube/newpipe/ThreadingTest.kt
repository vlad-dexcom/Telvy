package tv.telvy.data.youtube.newpipe

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.schabi.newpipe.extractor.downloader.Request
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class ThreadingTest : LogCheckingTest() {
    @Test
    fun ac21CancellationAbortsTheBlockedEngineRequestAndPropagates() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val engineCancelled = CompletableDeferred<Unit>()
        val engine = MockEngine {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                engineCancelled.complete(Unit)
            }
        }
        val client = createHttpClient(engine, NetworkConfig(userAgent = "test"))
        FixtureSupport.resetNewPipeState()
        val source = NewPipeYouTubeSourceFactory.install(
            KtorDownloader(client, FixtureSupport.defaultConfig.maxResponseBytes),
            FixtureSupport.defaultConfig,
            UnavailablePoTokenProvider,
            DefaultDispatcherProvider,
            Clock.System,
        )
        val outcome = CompletableDeferred<Any?>()
        val job = launch {
            try {
                outcome.complete(source.videoDetails(VideoId(NewPipeData.VIDEO_ID)))
            } catch (e: CancellationException) {
                outcome.complete(e)
                throw e
            }
        }
        withTimeout(10.seconds) { started.await() }
        val mark = TimeSource.Monotonic.markNow()
        job.cancel()
        withTimeout(1.seconds) { engineCancelled.await() }
        assertTrue(mark.elapsedNow() < 1.seconds)
        assertIs<CancellationException>(withTimeout(5.seconds) { outcome.await() })
    }

    @Test
    fun ac21CancelledExtractionSendsNoFurtherRequestsEvenIfNewPipeSwallowsTheFailure() = runBlocking<Unit> {
        val engineRequests = java.util.concurrent.atomic.AtomicInteger()
        val secondStarted = CompletableDeferred<Unit>()
        val engine = MockEngine {
            if (engineRequests.incrementAndGet() == 2) {
                secondStarted.complete(Unit)
                awaitCancellation()
            }
            respond("ok")
        }
        val downloader = KtorDownloader(createHttpClient(engine, NetworkConfig(userAgent = "test")), 1_000)
        val swallowed = mutableListOf<Throwable>()
        // Like NewPipe 0.27.1 (fetchWebClientMetadataAndSetThumbnails): failures of a request are caught and the
        // extraction goes on with the next request.
        val gateway = FakeGateway().apply {
            onStreamInfo = {
                repeat(5) { i ->
                    try {
                        downloader.execute(Request.newBuilder().get("https://www.youtube.com/r$i").build())
                    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                        swallowed += e
                    }
                }
                NewPipeData.streamInfo(it.value)
            }
        }
        val source = sourceWith(gateway, dispatchers = DefaultDispatcherProvider, clock = FakeClock())
        val job = launch { source.streams(VideoId(NewPipeData.VIDEO_ID)) }
        withTimeout(10.seconds) { secondStarted.await() }
        job.cancel()
        withTimeout(5.seconds) { job.join() }
        assertEquals(2, engineRequests.get(), "requests were sent after cancellation")
        assertTrue(swallowed.isNotEmpty() && swallowed.all { it is java.io.InterruptedIOException }, "$swallowed")
    }

    @Test
    fun ac22ExtractorWorkRunsOnTheIoDispatcher() = runTest {
        val testDispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
        val io = MarkingDispatcher(testDispatchers.io)
        val dispatchers = object : DispatcherProvider {
            override val main = testDispatchers.main
            override val io: CoroutineDispatcher = io
            override val default = testDispatchers.default
        }
        val onIo = mutableListOf<Boolean>()
        val gateway = FakeGateway().apply { onAny = { onIo += MarkingDispatcher.active.get() == true } }
        val source = sourceWith(gateway, dispatchers = dispatchers, clock = FakeClock())
        source.videoDetails(VideoId(NewPipeData.VIDEO_ID)).success()
        source.search("q").success()
        source.searchSuggestions("q").success()
        source.trending(tv.telvy.data.youtube.api.TrendingCategory.Live).success()
        assertEquals(4, onIo.size)
        assertTrue(onIo.all { it }, "gateway ran outside DispatcherProvider.io: $onIo")
    }

    /** Delegates to [delegate] and marks the thread while one of its tasks runs. */
    private class MarkingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(context) {
                active.set(true)
                try {
                    block.run()
                } finally {
                    active.set(false)
                }
            }
        }

        companion object {
            val active = ThreadLocal<Boolean>()
        }
    }
}
