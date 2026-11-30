package tv.telvy

import android.app.Application
import android.app.SearchManager
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.BaseColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.search.external.GlobalSearchRows
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * voice-search AC-20…AC-23, AC-25: GlobalSearchProvider over a fake public source. A plain Application keeps the app
 * graph out; each test starts Koin with exactly what it needs plus [AccountTripwires].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GlobalSearchProviderTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val authority = context.packageName + ".globalsearch"
    private val source = FakeYouTubeSource().apply {
        searchResult = AppResult.Success(SearchResult(items, null, null, false))
    }
    private val settings = FakeSettings()
    private val tripwires = AccountTripwires()
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun setUp() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        Log.sink = previousSink
        Log.minLevel = previousLevel
        // AC-20: nothing logged contains a query or a video ID.
        logs.entries.forEach { entry ->
            val text = entry.toString()
            assertTrue(listOf(QUERY, ID_PREFIX).none { it in text }, text)
        }
    }

    private fun startKoin(source: YouTubeSource = this.source) {
        startKoin {
            modules(
                tripwires.module,
                module {
                    single<YouTubeSource> { source }
                    single<Settings> { settings }
                },
            )
        }
    }

    private fun provider() = Robolectric.setupContentProvider(GlobalSearchProvider::class.java, authority)

    private fun uri(path: String) = Uri.parse("content://$authority/$path")

    private fun Cursor.rows(): List<Map<String, Any?>> = buildList {
        while (moveToNext()) add(columnNames.associateWith { name -> getString(getColumnIndexOrThrow(name)) })
    }

    @Test
    fun ac20PathAndSelectionArgsQueries() {
        startKoin()
        val fromPath = provider().query(uri("search_suggest_query/$QUERY"), null, null, null, null)
        assertEquals(Columns, fromPath.columnNames.toList())
        val rows = fromPath.rows()
        assertEquals(GlobalSearchRows.MAX_ROWS, rows.size)
        val first = rows.first()
        assertEquals("Title 1", first[SearchManager.SUGGEST_COLUMN_TEXT_1])
        assertEquals("Channel", first[SearchManager.SUGGEST_COLUMN_TEXT_2])
        assertEquals("telvy://video/${ID_PREFIX}0001", first[SearchManager.SUGGEST_COLUMN_INTENT_DATA])
        assertEquals("https://i.ytimg.com/vi/x/hq.jpg", first[SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE])
        assertEquals("60000", first[SearchManager.SUGGEST_COLUMN_DURATION])
        assertEquals("0", first[SearchManager.SUGGEST_COLUMN_IS_LIVE])
        // Non-allow-listed thumbnail host → no image; the channel item is dropped.
        assertNull(rows[1][SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE])
        assertTrue(rows.none { (it[SearchManager.SUGGEST_COLUMN_TEXT_1] as String).startsWith("Ch") })

        val fromArgs = provider().query(uri("search_suggest_query"), null, " ?", arrayOf("  $QUERY "), null)
        assertEquals(GlobalSearchRows.MAX_ROWS, fromArgs.count)
        val limited = provider().query(uri("search_suggest_query/$QUERY?limit=3"), null, null, null, null)
        assertEquals(3, limited.count)
        assertEquals(List(3) { "search($QUERY, ${SearchFilter.Videos}, false)" }, source.calls)
    }

    /** AC-21: only YouTubeSource and Settings are resolved; nothing account-side or stored is created. */
    @Test
    fun ac21ResolvesOnlyPublicSourceAndSettings() {
        startKoin()
        provider().query(uri("search_suggest_query/$QUERY"), null, null, null, null).close()
        assertEquals(emptyList(), tripwires.created)
        assertEquals(emptyMap(), settings.values.value)
    }

    @Test
    fun ac22EmptyCursorWithoutRequest() {
        startKoin()
        val blank = provider().query(uri("search_suggest_query"), null, null, arrayOf("   "), null)
        assertEquals(Columns, blank.columnNames.toList())
        assertEquals(0, blank.count)
        for (path in listOf("", "videos", SearchManager.SUGGEST_URI_PATH_SHORTCUT, "search_suggest_query/a/b")) {
            assertEquals(0, provider().query(uri(path), null, null, arrayOf(QUERY), null).count, path)
        }
        assertEquals(
            0,
            provider().query(
                Uri.parse("content://other.authority/search_suggest_query/x"),
                null,
                null,
                null,
                null
            ).count
        )
        settings.values.value = mapOf("tv_global_search_enabled" to false)
        assertEquals(0, provider().query(uri("search_suggest_query/$QUERY"), null, null, null, null).count)
        assertEquals(emptyList(), source.calls)
    }

    @Test
    fun ac22KoinNotStarted() {
        val cursor = provider().query(uri("search_suggest_query/$QUERY"), null, null, null, null)
        assertEquals(Columns, cursor.columnNames.toList())
        assertEquals(0, cursor.count)
        assertEquals(emptyList(), source.calls)
    }

    /** AC-22: cancelling the CancellationSignal cancels the source call and returns an empty cursor. */
    @Test
    fun ac22CancellationSignalCancelsSourceCall() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        startKoin(
            HangingSource(onStart = { started.complete(Unit) }, onCancel = { cancelled.complete(Unit) }),
        )
        val signal = CancellationSignal()
        val canceller = thread {
            kotlinx.coroutines.runBlocking { started.await() }
            signal.cancel()
        }
        val cursor = provider().query(uri("search_suggest_query/$QUERY"), null, null, null, null, signal)
        canceller.join()
        assertEquals(0, cursor.count)
        assertTrue(cancelled.isCompleted)
    }

    /** AC-22: a source that never completes gives no rows after GlobalSearchRows.Timeout (virtual time). */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun ac22TimeoutGivesNoRows() = runTest {
        var cancelled = false
        val query = GlobalSearchQuery(HangingSource(onCancel = { cancelled = true }), settings)
        val rows = async { query.rows(QUERY, GlobalSearchRows.MAX_ROWS) }
        advanceTimeBy(GlobalSearchRows.Timeout - 1.milliseconds)
        runCurrent()
        assertEquals(false, rows.isCompleted)
        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(emptyList(), rows.await())
        assertTrue(cancelled)
        assertEquals(5.seconds, GlobalSearchRows.Timeout)
    }

    @Test
    fun ac23ReadOnlyAndType() {
        val provider = provider()
        val target = uri("search_suggest_query")
        assertFailsWith<UnsupportedOperationException> { provider.insert(target, ContentValues()) }
        assertFailsWith<UnsupportedOperationException> { provider.update(target, ContentValues(), null, null) }
        assertFailsWith<UnsupportedOperationException> { provider.delete(target, null, null) }
        assertFailsWith<UnsupportedOperationException> { provider.bulkInsert(target, arrayOf(ContentValues())) }
        assertFailsWith<UnsupportedOperationException> { provider.call("m", null, null) }
        assertFailsWith<UnsupportedOperationException> { provider.call(authority, "m", null, null) }
        assertFailsWith<UnsupportedOperationException> { provider.openFile(target, "r") }
        assertFailsWith<UnsupportedOperationException> { provider.openFile(target, "r", null) }
        assertEquals(SearchManager.SUGGEST_MIME_TYPE, provider.getType(target))
        assertEquals(SearchManager.SUGGEST_MIME_TYPE, provider.getType(uri("search_suggest_query/x")))
        assertNull(provider.getType(uri("videos")))
        assertNull(provider.getType(uri(SearchManager.SUGGEST_URI_PATH_SHORTCUT)))
    }

    /** AC-25: searchable.xml's authority resource equals the provider authority of this variant. */
    @Test
    fun ac25AuthorityResourceMatchesVariant() {
        assertEquals(authority, context.getString(R.string.global_search_authority))
        assertTrue(context.packageName == "tv.telvy" || context.packageName == "tv.telvy.foss", context.packageName)
        val info = context.packageManager.resolveContentProvider(authority, 0)!!
        assertEquals(GlobalSearchProvider::class.java.name, info.name)
        assertEquals("android.permission.GLOBAL_SEARCH", info.readPermission)
        assertEquals("android.permission.GLOBAL_SEARCH", info.writePermission)
    }

    /** search() suspends until cancelled. */
    private class HangingSource(
        private val onStart: () -> Unit = {},
        private val onCancel: () -> Unit,
    ) : YouTubeSource by FakeYouTubeSource() {
        override suspend fun search(query: String, filter: SearchFilter, page: PageToken?): AppResult<SearchResult> {
            onStart()
            try {
                awaitCancellation()
            } finally {
                onCancel()
            }
        }
    }

    private companion object {
        const val QUERY = "secretcats"
        const val ID_PREFIX = "vid0000"
        const val ALLOWED_IMAGE = "https://i.ytimg.com/vi/x/hq.jpg"

        val Columns = listOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
            SearchManager.SUGGEST_COLUMN_DURATION,
            SearchManager.SUGGEST_COLUMN_IS_LIVE,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA,
        )

        fun video(n: Int, thumbnail: String) = ContentItem.VideoItem(
            Video(
                id = VideoId(ID_PREFIX + n.toString().padStart(4, '0')),
                title = "Title $n",
                channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
                duration = 60.seconds,
                viewCount = null,
                publishedAt = null,
                thumbnails = listOf(Thumbnail(thumbnail, 480, 360)),
                isLive = false,
            ),
        )

        private val channel = Channel(ChannelId("UC" + "d".repeat(22)), "Ch", emptyList(), null)

        val items: List<ContentItem> = listOf(ContentItem.ChannelItem(channel, null, null)) +
            (1..12).map { video(it, if (it == 2) "https://evil.example.com/x.jpg" else ALLOWED_IMAGE) }
    }
}
