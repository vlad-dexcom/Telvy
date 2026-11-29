package tv.telvy.feature.search

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.database.createDatabase
import tv.telvy.core.testing.FakeClock
import java.util.Properties
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DatabaseSearchHistoryRepositoryTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TelvyDatabase.Schema)
    private val db = createDatabase(driver)
    private val clock = FakeClock()

    @AfterTest
    fun close() = driver.close()

    private fun searchedAt(query: String): Long = driver.executeQuery(
        null,
        "SELECT searched_at_ms FROM search_history WHERE query = ?",
        { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0)!!)
        },
        1,
    ) { bindString(0, query) }.value

    /** Counts dispatches to io; main and default must never be used. */
    private class Dispatchers(io: CoroutineDispatcher) : DispatcherProvider {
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

    /** AC-20: add upserts with the clock time, observe returns the latest first with the limit, remove/clear work. */
    @Test
    fun ac20AddObserveRemoveClear() = runTest {
        val dispatchers = Dispatchers(StandardTestDispatcher(testScheduler))
        val repo = DatabaseSearchHistoryRepository(db, clock, dispatchers)
        listOf("a", "b", "c").forEach {
            repo.add(it)
            clock.advanceBy(1.seconds)
        }
        assertEquals(listOf("c", "b", "a"), repo.observe().first())
        assertEquals(listOf("c", "b"), repo.observe(limit = 2).first())

        repo.add("a")
        assertEquals(listOf("a", "c", "b"), repo.observe().first())
        assertEquals(3_000L, searchedAt("a"))

        repo.remove("c")
        assertEquals(listOf("a", "b"), repo.observe().first())
        repo.clear()
        assertEquals(emptyList(), repo.observe().first())
        assertTrue(dispatchers.ioDispatches >= 9, "every operation ran on dispatchers.io")
    }

    /** AC-20: the table keeps at most 100 entries (the oldest are dropped). */
    @Test
    fun ac20KeepsLatest100() = runTest {
        val repo = DatabaseSearchHistoryRepository(db, clock, Dispatchers(StandardTestDispatcher(testScheduler)))
        repeat(105) {
            repo.add("q$it")
            clock.advanceBy(1.seconds)
        }
        val all = repo.observe(limit = 1000).first()
        assertEquals(100, all.size)
        assertEquals("q104", all.first())
        assertEquals("q5", all.last())
    }
}
