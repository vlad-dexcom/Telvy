package tv.telvy.core.ui.component

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.core.testing.RecordingLogSink
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** video-card-menu AC-1…AC-5, AC-19: `ChannelLookup` rules (§3.2) with a gated fake `details` and virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChannelLookupTest {
    private val channel = ChannelId("UCuAXFkgsw1L7xaCfnd5JJOw")
    private val other = ChannelId("UC_x5XG1OV2P6uZZ5FSM9Ttw")
    private val previousSink = Log.sink
    private val previousLevel = Log.minLevel

    /** Gated `details`: each call waits for its gate; records calls and cancellations. */
    private class Details {
        val calls = mutableListOf<VideoId>()
        val gates = mutableListOf<CompletableDeferred<AppResult<Video>>>()
        var cancelled = 0
        var ignoreCancellation = false

        suspend fun call(id: VideoId): AppResult<Video> {
            calls += id
            val gate = CompletableDeferred<AppResult<Video>>()
            gates += gate
            return try {
                if (ignoreCancellation) withContext(NonCancellable) { gate.await() } else gate.await()
            } catch (e: CancellationException) {
                cancelled++
                throw e
            }
        }
    }

    private fun idless(n: Int): Video = Fixtures.video.copy(
        id = VideoId("vid" + n.toString().padStart(8, '0')),
        channel = ChannelRef(null, "Name $n"),
    )

    private fun withChannel(video: Video, id: ChannelId?): Video = video.copy(channel = ChannelRef(id, "x"))

    private fun TestScope.lookup(details: Details) = ChannelLookup(backgroundScope, details::call)

    /** Every test logs into a recording sink (android.util.Log is not available in host tests). */
    @BeforeTest
    fun installSink() {
        Log.sink = RecordingLogSink()
    }

    @AfterTest
    fun restoreLog() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
    }

    @Test
    fun ac1KnownIdOpensWithoutRequest() = runTest {
        val details = Details()
        val lookup = lookup(details)
        lookup.prepare(Fixtures.video)
        runCurrent()
        assertNull(lookup.target.value)
        lookup.open(Fixtures.video)
        runCurrent()
        assertEquals(Fixtures.video.channel.id, lookup.toOpen.value)
        assertEquals(0, details.calls.size)
        lookup.opened()
        assertNull(lookup.toOpen.value)
    }

    @Test
    fun ac2LazyLookupCachesAndOpensOnSuccess() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.prepare(video)
        runCurrent()
        assertEquals(listOf(video.id), details.calls)
        assertEquals(ChannelTarget.Resolving(video.id, opening = false), lookup.target.value)
        lookup.open(video)
        runCurrent()
        assertEquals(1, details.calls.size)
        assertEquals(ChannelTarget.Resolving(video.id, opening = true), lookup.target.value)
        assertNull(lookup.toOpen.value)
        details.gates.single().complete(AppResult.Success(withChannel(video, channel)))
        runCurrent()
        assertEquals(channel, lookup.toOpen.value)
        assertEquals(ChannelTarget.Resolved(video.id, channel), lookup.target.value)
        lookup.opened()
        lookup.close()
        lookup.prepare(video)
        runCurrent()
        assertEquals(1, details.calls.size)
        assertEquals(ChannelTarget.Resolved(video.id, channel), lookup.target.value)
        lookup.open(video)
        assertEquals(channel, lookup.toOpen.value)
    }

    @Test
    fun ac2SuccessWithoutSelectionDoesNotOpen() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.prepare(video)
        runCurrent()
        details.gates.single().complete(AppResult.Success(withChannel(video, channel)))
        runCurrent()
        assertEquals(ChannelTarget.Resolved(video.id, channel), lookup.target.value)
        assertNull(lookup.toOpen.value)
    }

    @Test
    fun ac2CacheEvictsLeastRecentlyUsed() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val videos = (0..ChannelLookup.CacheSize).map { idless(it) }
        videos.take(ChannelLookup.CacheSize).forEach { video ->
            lookup.prepare(video)
            runCurrent()
            details.gates.last().complete(AppResult.Success(withChannel(video, channel)))
            runCurrent()
        }
        // Touch the first entry: the second becomes the least recently used.
        lookup.prepare(videos[0])
        runCurrent()
        assertEquals(ChannelLookup.CacheSize, details.calls.size)
        val newest = videos[ChannelLookup.CacheSize]
        lookup.prepare(newest)
        runCurrent()
        details.gates.last().complete(AppResult.Success(withChannel(newest, channel)))
        runCurrent()
        val before = details.calls.size
        lookup.prepare(videos[0])
        runCurrent()
        assertEquals(before, details.calls.size, "recently used entry stays cached")
        lookup.prepare(videos[1])
        runCurrent()
        assertEquals(before + 1, details.calls.size, "least recently used entry was evicted")
    }

    @Test
    fun ac3ForeignOrChannelLessResultFails() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.open(video)
        runCurrent()
        details.gates.single().complete(AppResult.Success(withChannel(idless(2), channel)))
        runCurrent()
        assertIs<AppError.Parsing>(assertIs<ChannelTarget.Failed>(lookup.target.value).error)
        assertNull(lookup.toOpen.value)

        lookup.open(video)
        runCurrent()
        details.gates.last().complete(AppResult.Success(withChannel(video, null)))
        runCurrent()
        assertIs<AppError.Parsing>(assertIs<ChannelTarget.Failed>(lookup.target.value).error)
        assertNull(lookup.toOpen.value)
    }

    @Test
    fun ac3NetworkFailureThenRetryMakesOneCall() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.prepare(video)
        runCurrent()
        details.gates.single().complete(AppResult.Failure(AppError.Network("boom ${video.id.value}")))
        runCurrent()
        val failed = assertIs<ChannelTarget.Failed>(lookup.target.value)
        assertIs<AppError.Network>(failed.error)
        assertFalse(failed.error.message.contains(video.id.value), "generic message")
        lookup.prepare(video)
        runCurrent()
        assertEquals(1, details.calls.size, "prepare does not retry")
        lookup.open(video)
        runCurrent()
        assertEquals(2, details.calls.size)
        assertEquals(ChannelTarget.Resolving(video.id, opening = true), lookup.target.value)
        details.gates.last().complete(AppResult.Success(withChannel(video, channel)))
        runCurrent()
        assertEquals(channel, lookup.toOpen.value)
    }

    @Test
    fun ac4TimeoutFailsWithNetworkAfterFifteenSeconds() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.open(video)
        advanceTimeBy(ChannelLookupTimeout - 1.milliseconds)
        runCurrent()
        assertIs<ChannelTarget.Resolving>(lookup.target.value)
        advanceTimeBy(2.milliseconds)
        runCurrent()
        val failed = assertIs<ChannelTarget.Failed>(lookup.target.value)
        assertEquals(AppError.Network("Channel lookup timed out"), failed.error)
        assertNull(lookup.toOpen.value)
    }

    @Test
    fun ac5CloseCancelsAndDropsLateResult() = runTest {
        val details = Details().apply { ignoreCancellation = true }
        val lookup = lookup(details)
        val video = idless(1)
        lookup.open(video)
        runCurrent()
        lookup.close()
        runCurrent()
        assertNull(lookup.target.value)
        details.gates.single().complete(AppResult.Success(withChannel(video, channel)))
        runCurrent()
        assertNull(lookup.target.value)
        assertNull(lookup.toOpen.value)
    }

    @Test
    fun ac5CloseCancelsTheCall() = runTest {
        val details = Details()
        val lookup = lookup(details)
        lookup.open(idless(1))
        runCurrent()
        lookup.close()
        runCurrent()
        assertEquals(1, details.cancelled)
    }

    @Test
    fun ac5PrepareOfAnotherVideoCancelsAndDropsLateResult() = runTest {
        val details = Details().apply { ignoreCancellation = true }
        val lookup = lookup(details)
        val a = idless(1)
        val b = idless(2)
        lookup.open(a)
        runCurrent()
        lookup.prepare(b)
        runCurrent()
        assertEquals(listOf(a.id, b.id), details.calls)
        // A's call ignores cancellation and finishes late: its result is dropped.
        details.gates[0].complete(AppResult.Success(withChannel(a, other)))
        runCurrent()
        assertEquals(ChannelTarget.Resolving(b.id, opening = false), lookup.target.value)
        assertNull(lookup.toOpen.value)
        lookup.close()
        lookup.prepare(a)
        runCurrent()
        assertEquals(3, details.calls.size, "a dropped result is not cached")
    }

    @Test
    fun ac5ResetClearsTargetToOpenAndCache() = runTest {
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.open(video)
        runCurrent()
        details.gates.single().complete(AppResult.Success(withChannel(video, channel)))
        runCurrent()
        assertEquals(channel, lookup.toOpen.value)
        lookup.reset()
        assertNull(lookup.target.value)
        assertNull(lookup.toOpen.value)
        lookup.prepare(video)
        runCurrent()
        assertEquals(2, details.calls.size)
    }

    /** AC-19 (§5 3.8): no video ID, channel ID, title or channel name in toString() or logs. */
    @Test
    fun ac19NoIdsInToStringOrLogs() = runTest {
        val sink = RecordingLogSink()
        Log.sink = sink
        Log.minLevel = LogLevel.Verbose
        val details = Details()
        val lookup = lookup(details)
        val video = idless(1)
        lookup.open(video)
        runCurrent()
        details.gates.single().complete(AppResult.Failure(AppError.Http(404, "missing ${video.id.value}")))
        runCurrent()
        val states = listOf(
            lookup.target.value,
            ChannelTarget.Resolving(video.id, true),
            ChannelTarget.Resolved(video.id, channel),
        ).joinToString()
        val logged = sink.entries.joinToString { it.message }
        assertTrue(logged.isNotEmpty())
        listOf(video.id.value, channel.value, video.title, video.channel.name).forEach {
            assertFalse(states.contains(it), "toString leaks")
            assertFalse(logged.contains(it), "log leaks")
        }
        val error = assertIs<ChannelTarget.Failed>(lookup.target.value).error
        assertFalse(error.message.contains(video.id.value))
    }
}
