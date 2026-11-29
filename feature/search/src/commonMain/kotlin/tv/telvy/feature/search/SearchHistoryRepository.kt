package tv.telvy.feature.search

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.TelvyDatabase
import kotlin.time.Clock

public interface SearchHistoryRepository {
    /** Most recent first; at most [limit]. */
    public fun observe(limit: Int = 20): Flow<List<String>>

    /** Upsert with Clock.now(); the table keeps the latest 100. */
    public suspend fun add(query: String)

    public suspend fun remove(query: String)

    public suspend fun clear()
}

/** SQLDelight search_history from :core:database; all I/O on DispatcherProvider.io. */
public class DatabaseSearchHistoryRepository(
    db: TelvyDatabase,
    private val clock: Clock,
    private val dispatchers: DispatcherProvider,
) : SearchHistoryRepository {
    private val queries = db.searchHistoryQueries

    override fun observe(limit: Int): Flow<List<String>> =
        queries.selectRecent(limit.toLong()).asFlow().mapToList(dispatchers.io)

    override suspend fun add(query: String): Unit = withContext(dispatchers.io) {
        queries.record(query, clock.now().toEpochMilliseconds())
    }

    override suspend fun remove(query: String): Unit = withContext(dispatchers.io) { queries.deleteQuery(query) }

    override suspend fun clear(): Unit = withContext(dispatchers.io) { queries.deleteAll() }
}
