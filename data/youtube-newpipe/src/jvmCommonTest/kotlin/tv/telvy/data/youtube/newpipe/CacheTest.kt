package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CacheTest : LogCheckingTest() {
    private val id = VideoId(NewPipeData.VIDEO_ID)
    private val clock = FakeClock(Instant.fromEpochSeconds(1_800_000_000))

    @Test
    fun ac23OneExtractionWithinTtlAndNewOneAfterTtlOrLocaleChange() = runTest {
        val gateway = FakeGateway()
        val source =
            sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = clock
            )
        source.videoDetails(id).success()
        source.streams(id).success()
        source.related(id).success()
        assertEquals(1, gateway.count("streamInfo"))
        clock.advanceBy(5.minutes)
        source.streams(id).success()
        assertEquals(2, gateway.count("streamInfo"))
        source.updateLocale("de-DE", "DE")
        assertEquals(1, gateway.count("setLocale:de-DE:DE"))
        source.videoDetails(id).success()
        assertEquals(3, gateway.count("streamInfo"))
    }

    @Test
    fun ac23CacheIsBoundedAndFailuresAreNotCached() = runTest {
        var fail = true
        val gateway = FakeGateway().apply {
            onStreamInfo = {
                if (fail && it.value == "failfailfai") error("boom") else NewPipeData.streamInfo(it.value)
            }
        }
        val config = FixtureSupport.defaultConfig.copy(cacheSize = 3)
        val source =
            sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = clock,
                config = config
            )
        listOf(
            "aaaaaaaaaa1",
            "aaaaaaaaaa2",
            "aaaaaaaaaa3",
            "aaaaaaaaaa4"
        ).forEach { source.streams(VideoId(it)).success() }
        assertEquals(3, source.cachedExtractions)
        source.streams(VideoId("aaaaaaaaaa1")).success() // evicted as least recently used
        assertEquals(5, gateway.count("streamInfo"))
        val failing = VideoId("failfailfai")
        source.streams(failing).failure()
        fail = false
        source.streams(failing).success()
        assertEquals(7, gateway.count("streamInfo"))
    }

    @Test
    fun ac23EntriesExpiringWithinTtlAreNotServed() = runTest {
        val expire = clock.now.epochSeconds + 2 * 60 // URLs expire in 2 min, within the 5-min TTL
        val gateway = FakeGateway().apply {
            onStreamInfo = {
                NewPipeData.streamInfo(
                    it.value,
                    video = listOf(
                        NewPipeData.videoStream(248, "vp9", url = NewPipeData.streamUrl(248, expire = expire)),
                    ),
                    audio = emptyList(),
                )
            }
        }
        val source =
            sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = clock
            )
        source.streams(id).success()
        source.streams(id).success()
        assertEquals(2, gateway.count("streamInfo"))
    }

    @Test
    fun ac24RefreshReExtractsAndInvalidatesOnlyAfterPot() = runTest {
        var withPot = false
        val gateway = FakeGateway().apply {
            onStreamInfo = {
                val url = NewPipeData.streamUrl(248, extra = if (withPot) "&pot=TOKEN" else "")
                NewPipeData.streamInfo(it.value, video = listOf(NewPipeData.videoStream(248, "vp9", url = url)))
            }
        }
        val provider = FakePoTokenProvider()
        val source = sourceWith(gateway, provider, TestDispatcherProvider(StandardTestDispatcher(testScheduler)), clock)
        source.streams(id).success()
        source.streams(id, refresh = true).success()
        assertEquals(2, gateway.count("streamInfo"))
        assertEquals(0, provider.invalidations.get())
        withPot = true
        source.streams(id, refresh = true).success() // previous result had no pot
        assertEquals(0, provider.invalidations.get())
        source.streams(id, refresh = true).success() // previous result carried pot
        assertEquals(1, provider.invalidations.get())
        assertEquals(4, gateway.count("streamInfo"))
        clock.advanceBy(30.seconds)
        source.streams(id).success()
        assertEquals(4, gateway.count("streamInfo"))
    }

    @Test
    fun ac24ThrowingInvalidateIsAFailureNotAnException() = runTest {
        val gateway = FakeGateway().apply {
            onStreamInfo = {
                val url = NewPipeData.streamUrl(248, extra = "&pot=TOKEN")
                NewPipeData.streamInfo(it.value, video = listOf(NewPipeData.videoStream(248, "vp9", url = url)))
            }
        }
        val provider = object : tv.telvy.data.youtube.api.PoTokenProvider by FakePoTokenProvider() {
            override suspend fun invalidate() = error("provider bug")
        }
        val source = sourceWith(gateway, provider, TestDispatcherProvider(StandardTestDispatcher(testScheduler)), clock)
        source.streams(id).success()
        source.streams(id, refresh = true).failure()
    }
}
