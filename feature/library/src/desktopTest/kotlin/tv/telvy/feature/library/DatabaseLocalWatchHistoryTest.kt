@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.library

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.database.createDatabase
import tv.telvy.core.model.YouTubeImagePolicy
import tv.telvy.core.testing.FakeClock
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PlaybackSubject
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.security.MessageDigest
import java.util.Properties
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class DatabaseLocalWatchHistoryTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TelvyDatabase.Schema)
    private val db = createDatabase(driver)
    private val clock = FakeClock(Instant.fromEpochMilliseconds(1_000))
    private val ownerA = HistoryOwner.account(accountA.id)
    private val ownerB = HistoryOwner.account(accountB.id)

    @AfterTest
    fun close() = driver.close()

    /** Counts dispatches to io; main and default must never be used. */
    private class IoOnly(io: CoroutineDispatcher) : DispatcherProvider {
        var ioDispatches = 0
        override val io: CoroutineDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                ioDispatches++
                io.dispatch(context, block)
            }
        }
        override val main: CoroutineDispatcher get() = error("main used for I/O")
        override val default: CoroutineDispatcher get() = error("default used for I/O")
    }

    private fun rows(sql: String): List<List<String?>> = driver.executeQuery(
        null,
        sql,
        { cursor ->
            val out = mutableListOf<List<String?>>()
            while (cursor.next().value) out += (0 until COLUMNS).map { cursor.getString(it) }
            QueryResult.Value(out)
        },
        0,
    ).value

    /** AC-5: upsert by (owner, video) with the clock time, newest first, limit, owners apart, trim, clear, retain. */
    @Test
    fun ac5PutObserveClearRetain() = runTest {
        val dispatchers = IoOnly(StandardTestDispatcher(testScheduler))
        val history = DatabaseLocalWatchHistory(db, clock, dispatchers)
        for (n in 1..3) {
            history.put(HistoryOwner.Guest, localEntry(n, n.seconds))
            clock.advanceBy(1.seconds)
        }
        history.put(HistoryOwner.Guest, localEntry(1, 42.seconds))
        history.put(ownerA, localEntry(7, 1.seconds))
        history.put(ownerB, localEntry(8, 1.seconds))

        val guest = history.observe(HistoryOwner.Guest).first()
        assertEquals(listOf(1, 3, 2).map { videoId(it) }, guest.map { it.video })
        assertEquals(42.seconds, guest.first().position)
        assertEquals(clock.now(), guest.first().updatedAt)
        assertEquals(2, history.observe(HistoryOwner.Guest, limit = 2).first().size)
        assertEquals(listOf(videoId(7)), history.observe(ownerA).first().map { it.video })
        assertEquals(42.seconds, history.get(HistoryOwner.Guest, videoId(1))?.position)
        assertNull(history.get(ownerA, videoId(1)))

        history.clear(HistoryOwner.Guest)
        assertTrue(history.observe(HistoryOwner.Guest).first().isEmpty())
        assertEquals(1, history.observe(ownerA).first().size)

        history.put(HistoryOwner.Guest, localEntry(1, 1.seconds))
        history.retainAccounts(setOf(ownerA))
        assertEquals(1, history.observe(HistoryOwner.Guest).first().size)
        assertEquals(1, history.observe(ownerA).first().size)
        assertTrue(history.observe(ownerB).first().isEmpty())
        history.retainAccounts(emptySet())
        assertTrue(history.observe(ownerA).first().isEmpty())
        assertEquals(1, history.observe(HistoryOwner.Guest).first().size)
        assertTrue(dispatchers.ioDispatches > 0)
    }

    /** continue-watching AC-7: remove(owner, v) deletes only that row, on io. */
    @Test
    fun cwAc7RemoveDeletesOnlyThatOwnersRow() = runTest {
        val dispatchers = IoOnly(StandardTestDispatcher(testScheduler))
        val history = DatabaseLocalWatchHistory(db, clock, dispatchers)
        listOf(HistoryOwner.Guest, ownerA, ownerB).forEach { owner ->
            history.put(owner, localEntry(1, 30.seconds))
            history.put(owner, localEntry(2, 30.seconds))
        }
        val before = dispatchers.ioDispatches
        history.remove(ownerA, videoId(1))
        history.remove(ownerA, videoId(9)) // no such row: nothing happens
        assertTrue(dispatchers.ioDispatches > before)
        assertEquals(listOf(videoId(2)), history.observe(ownerA).first().map { it.video })
        listOf(HistoryOwner.Guest, ownerB).forEach { owner ->
            assertEquals(setOf(videoId(1), videoId(2)), history.observe(owner).first().map { it.video }.toSet())
        }
    }

    /** AC-5: an owner keeps its newest 500 rows; other owners are not trimmed. */
    @Test
    fun ac5TrimsToMaxEntriesPerOwner() = runTest {
        val history = DatabaseLocalWatchHistory(db, clock, IoOnly(StandardTestDispatcher(testScheduler)))
        history.put(ownerA, localEntry(9_999, 1.seconds))
        for (n in 1..LocalWatchHistory.MAX_ENTRIES_PER_OWNER + 5) {
            history.put(HistoryOwner.Guest, localEntry(n, 1.seconds))
            clock.advanceBy(1.seconds)
        }
        val guest = history.observe(HistoryOwner.Guest, limit = 1_000).first()
        assertEquals(LocalWatchHistory.MAX_ENTRIES_PER_OWNER, guest.size)
        assertEquals(videoId(505), guest.first().video)
        assertEquals(videoId(6), guest.last().video)
        assertEquals(1, history.observe(ownerA).first().size)
    }

    /** AC-6: `acct:` + 16 lowercase hex of SHA-256("wh:" + id); stable, distinct, and the raw ID is never stored. */
    @Test
    fun ac6OwnerIsAStableHash() = runTest {
        // Precomputed: sha256("wh:" + "a" × 32), first 16 hex characters.
        assertEquals("acct:93fe7ea4ee16856f", ownerA.key)
        val digest = MessageDigest.getInstance("SHA-256").digest("wh:${accountA.id}".toByteArray())
        assertEquals("acct:" + digest.joinToString("") { "%02x".format(it) }.take(16), ownerA.key)
        assertEquals(ownerA, HistoryOwner.account(accountA.id))
        assertNotEquals(ownerA, ownerB)
        assertTrue(Regex("acct:[0-9a-f]{16}").matches(ownerB.key))
        assertEquals("guest", HistoryOwner.Guest.key)

        val dispatchers = IoOnly(StandardTestDispatcher(testScheduler))
        val auth = TestAuthRepository(accounts = listOf(accountA), active = accountA)
        val first = DefaultPlaybackHistory(
            FakeAuthenticatedYouTube(),
            auth,
            DatabaseLocalWatchHistory(db, clock, dispatchers),
            FakeSettings(),
            clock,
            backgroundScope,
        )
        first.startRecording(PlaybackSubject(videoId(1), "Fixture title", fixtureChannel, 600.seconds, false))
            .finish(125.seconds)
        runCurrent()

        // A new instance on the same database (an app restart) finds the row.
        val second = DefaultPlaybackHistory(
            FakeAuthenticatedYouTube(),
            auth,
            DatabaseLocalWatchHistory(db, clock, dispatchers),
            FakeSettings(),
            clock,
            backgroundScope,
        )
        assertEquals(125.seconds, second.resumePosition(videoId(1), 600.seconds))

        val stored = rows("SELECT * FROM watch_history").flatten().filterNotNull()
        assertTrue(stored.isNotEmpty())
        stored.forEach { value ->
            listOf(accountA.id, EmailA, accountA.displayName).forEach { assertTrue(it !in value, value) }
        }
    }

    /** AC-7: rows with invalid IDs are skipped; guest entries carry exactly the two derived thumbnails. */
    @Test
    fun ac7InvalidRowsSkippedAndDerivedThumbnails() = runTest {
        val history = DatabaseLocalWatchHistory(db, clock, IoOnly(StandardTestDispatcher(testScheduler)))
        history.put(HistoryOwner.Guest, localEntry(1, 30.seconds))
        val q = db.watchHistoryQueries
        q.upsert("guest", "bad id", "T", fixtureChannel.id!!.value, "C", 1, 2, 5_000)
        q.upsert("guest", "bbbbbbbbbbb", "T", "not-a-channel", "C", 1, 2, 5_000)

        val entries = history.observe(HistoryOwner.Guest).first()
        assertEquals(listOf(videoId(1)), entries.map { it.video })
        assertNull(history.get(HistoryOwner.Guest, tv.telvy.core.model.VideoId("bbbbbbbbbbb")))

        val feed = entries.single().toFeedEntry()
        val video = (feed.item as ContentItem.VideoItem).video
        val id = videoId(1).value
        assertEquals(
            listOf("https://i.ytimg.com/vi/$id/mqdefault.jpg", "https://i.ytimg.com/vi/$id/hqdefault.jpg"),
            video.thumbnails.map { it.url },
        )
        assertEquals(listOf(320 to 180, 480 to 360), video.thumbnails.map { it.width to it.height })
        assertTrue(video.thumbnails.all { YouTubeImagePolicy.isAllowed(it.url) })
        assertEquals(0.05f, feed.progress?.fraction)
        assertEquals(30.seconds, feed.progress?.position)
    }

    /** A channel without an ID (2026 TV home tiles) is stored as an empty channel_id and read back as id = null. */
    @Test
    fun aChannelWithoutAnIdRoundTrips() = runTest {
        val history = DatabaseLocalWatchHistory(db, clock, IoOnly(StandardTestDispatcher(testScheduler)))
        val entry = localEntry(1, 30.seconds).copy(channel = tv.telvy.core.model.ChannelRef(null, "Name only"))
        history.put(HistoryOwner.Guest, entry)
        assertEquals(entry.channel, history.get(HistoryOwner.Guest, videoId(1))?.channel)
    }

    private companion object {
        const val COLUMNS = 8
    }
}
