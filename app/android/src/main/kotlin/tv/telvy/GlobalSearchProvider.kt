package tv.telvy

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.feature.search.external.ExternalRequest
import tv.telvy.feature.search.external.ExternalSearchInput
import tv.telvy.feature.search.external.ExternalSearchParser
import tv.telvy.feature.search.external.GlobalSearchRows
import kotlin.time.Duration

/**
 * voice-search §3.5: public video rows for Android TV system search. Exported only to holders of
 * `android.permission.GLOBAL_SEARCH` (`signature|privileged`), read-only, fixed columns, public data only: it
 * resolves exactly [YouTubeSource] and [Settings] from Koin and never an account, token, database or search history.
 */
@Suppress("TooManyFunctions") // Every ContentProvider entry point, overridden to reject writes and file access.
public class GlobalSearchProvider : ContentProvider() {
    /** Resolves nothing: Koin may not be started yet (providers are created before `Application.onCreate`). */
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor = query(uri, projection, selection, selectionArgs, sortOrder, null)

    /** [projection], [selection] text and [sortOrder] are ignored: the column set is fixed. */
    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        val cursor = MatrixCursor(Columns)
        val query = queryOf(uri, selectionArgs)
        val koin = KoinPlatform.getKoinOrNull()
        if (query == null || koin == null) return cursor
        val search = GlobalSearchQuery(koin.get(), koin.get())
        runBlockingCancellable(cancellationSignal) { search.rows(query, limitOf(uri)) }.forEach { row ->
            val live = if (row.isLive) 1 else 0
            cursor.addRow(
                arrayOf<Any?>(row.id, row.title, row.channel, row.thumbnailUrl, row.durationMs, live, row.intentData),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = if (isSuggestPath(uri)) SearchManager.SUGGEST_MIME_TYPE else null

    override fun insert(uri: Uri, values: ContentValues?): Uri = unsupported()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int =
        unsupported()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = unsupported()

    override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int = unsupported()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle = unsupported()

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle = unsupported()

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = unsupported()

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = unsupported()

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = unsupported()

    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor =
        unsupported()

    /**
     * `selectionArgs[0]`, else the `<q>` path segment, normalised with the Search rules (trim, collapse, ≤ 200 chars,
     * exactly as for `ACTION_SEARCH`); null for another path or a blank query.
     */
    private fun queryOf(uri: Uri, selectionArgs: Array<String>?): String? {
        val raw = (selectionArgs?.firstOrNull() ?: uri.pathSegments.getOrNull(1))?.takeIf { isSuggestPath(uri) }
        val request = raw?.let { ExternalSearchParser.parse(ExternalSearchInput(Intent.ACTION_SEARCH, it, null)) }
        return (request as? ExternalRequest.Search)?.query
    }

    /** `search_suggest_query` or `search_suggest_query/<q>` of this provider's authority, nothing else. */
    private fun isSuggestPath(uri: Uri): Boolean {
        val segments = uri.pathSegments
        return uri.scheme == "content" &&
            uri.authority == context?.packageName + AuthoritySuffix &&
            segments.size in 1..2 && segments[0] == SearchManager.SUGGEST_URI_PATH_QUERY
    }

    /** A positive `limit` query parameter caps the rows below [GlobalSearchRows.MAX_ROWS]. */
    private fun limitOf(uri: Uri): Int {
        val limit = uri.getQueryParameter(SearchManager.SUGGEST_PARAMETER_LIMIT)?.toIntOrNull()
        return if (limit != null && limit > 0) minOf(limit, GlobalSearchRows.MAX_ROWS) else GlobalSearchRows.MAX_ROWS
    }

    private fun unsupported(): Nothing = throw UnsupportedOperationException("GlobalSearchProvider is read-only")

    internal companion object {
        const val AuthoritySuffix = ".globalsearch"

        /** The fixed column set (voice-search §3.5). */
        val Columns: Array<String> = arrayOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
            SearchManager.SUGGEST_COLUMN_DURATION,
            SearchManager.SUGGEST_COLUMN_IS_LIVE,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA,
        )
    }
}

/**
 * Runs [block] on the binder thread with `runBlocking`; cancelling [signal] cancels the coroutine (and with it the
 * source call). A cancelled run returns no rows.
 */
internal fun runBlockingCancellable(
    signal: CancellationSignal?,
    block: suspend () -> List<GlobalSearchRows.Row>,
): List<GlobalSearchRows.Row> = try {
    runBlocking {
        val job = coroutineContext.job
        // Called immediately if the signal is already cancelled.
        signal?.setOnCancelListener { job.cancel() }
        try {
            block()
        } finally {
            signal?.setOnCancelListener(null)
        }
    }
} catch (_: CancellationException) {
    emptyList()
}

/**
 * The provider's data path (voice-search §3.5), testable with virtual time: nothing when
 * [AppSettings.TvGlobalSearchEnabled] is false (no request), else the first page of `search(query, Videos)` within
 * [timeout]. The source call runs detached and is cancelled on timeout or cancellation, so a source blocked in I/O
 * does not hold the system search UI past [timeout]. Writes nothing.
 */
internal class GlobalSearchQuery(
    private val source: YouTubeSource,
    private val settings: Settings,
    private val timeout: Duration = GlobalSearchRows.Timeout,
) {
    suspend fun rows(query: String, limit: Int): List<GlobalSearchRows.Row> {
        var call: Deferred<AppResult<SearchResult>>? = null
        try {
            val result = withTimeoutOrNull(timeout) {
                if (!settings.get(AppSettings.TvGlobalSearchEnabled)) return@withTimeoutOrNull null
                CoroutineScope(Dispatchers.Unconfined).async { source.search(query, SearchFilter.Videos, null) }
                    .also { call = it }
                    .await()
            }
            return when (result) {
                is AppResult.Success -> GlobalSearchRows.from(result.value.items).take(limit)
                // Error type only: the message may contain the query (§3.8).
                is AppResult.Failure -> emptyList<GlobalSearchRows.Row>().also {
                    Log.w(Tag) { "search failed: ${result.error::class.simpleName}" }
                }
                null -> emptyList()
            }
        } finally {
            call?.cancel()
        }
    }

    private companion object {
        const val Tag = "GlobalSearch"
    }
}
