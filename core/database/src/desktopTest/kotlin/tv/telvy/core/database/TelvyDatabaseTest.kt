package tv.telvy.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

class TelvyDatabaseTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TelvyDatabase.Schema)
    private val db = createDatabase(driver)

    @AfterTest
    fun close() {
        driver.close()
    }

    @Test
    fun ac25SchemaCreatesOnInMemoryDriverAtCurrentVersion() {
        // Version 2: library §3.3 migrated watch_history.
        assertEquals(2L, TelvyDatabase.Schema.version)
        val tables = driver.executeQuery(
            null,
            "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name",
            { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(0)!!
                app.cash.sqldelight.db.QueryResult.Value(names)
            },
            0,
        ).value
        assertEquals(listOf("queue_item", "search_history", "sponsorblock_category", "watch_history"), tables)
    }

    @Test
    fun ac25FileDatabaseIsCreatedAndReopened() {
        val dir = Files.createTempDirectory("db-test")
        try {
            val file = dir.resolve("nested/telvy.db").toFile()
            DatabaseDriverFactory(file).create().use { createDatabase(it).searchHistoryQueries.record("q", 1) }
            DatabaseDriverFactory(file).create().use { reopened ->
                val queries = createDatabase(reopened).searchHistoryQueries
                assertEquals(listOf("q"), queries.selectRecent(10).executeAsList())
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun ac26WatchHistoryKeepsOneRowPerOwnerAndVideoWithLatestPosition() {
        val q = db.watchHistoryQueries
        q.upsert("guest", "dQw4w9WgXcQ", "A", "UCuAXFkgsw1L7xaCfnd5JJOw", "C", 10_000, 200_000, 100)
        q.upsert("guest", "aaaaaaaaaaa", "B", "UCuAXFkgsw1L7xaCfnd5JJOw", "C", 5_000, 100_000, 200)
        q.upsert("guest", "dQw4w9WgXcQ", "A", "UCuAXFkgsw1L7xaCfnd5JJOw", "C", 42_000, 200_000, 300)
        q.upsert("acct:0123456789abcdef", "dQw4w9WgXcQ", "A", "UCuAXFkgsw1L7xaCfnd5JJOw", "C", 1_000, 200_000, 400)
        val rows = q.selectRecent("guest", 10).executeAsList()
        assertEquals(listOf("dQw4w9WgXcQ", "aaaaaaaaaaa"), rows.map { it.video_id })
        assertEquals(42_000L, rows.first().position_ms)
        assertEquals(42_000L, q.selectOne("guest", "dQw4w9WgXcQ").executeAsOne().position_ms)
        q.deleteOwner("guest")
        assertNull(q.selectOne("guest", "dQw4w9WgXcQ").executeAsOneOrNull())
        assertEquals(1_000L, q.selectOne("acct:0123456789abcdef", "dQw4w9WgXcQ").executeAsOne().position_ms)
    }

    @Test
    fun ac27SearchHistoryKeepsLatest100DistinctQueries() {
        val q = db.searchHistoryQueries
        for (i in 1..105) q.record("query $i", i.toLong())
        val recent = q.selectRecent(1_000).executeAsList()
        assertEquals(100, recent.size)
        assertEquals("query 105", recent.first())
        assertEquals("query 6", recent.last())

        q.record("query 50", 1_000)
        val afterRepeat = q.selectRecent(1_000).executeAsList()
        assertEquals(100, afterRepeat.size)
        assertEquals("query 50", afterRepeat.first())
        assertEquals(1, afterRepeat.count { it == "query 50" })
    }

    @Test
    fun ac28QueueRoundTrips() {
        val q = db.queueQueries
        q.insert(1, "bbbbbbbbbbb", "Second", "C")
        q.insert(0, "aaaaaaaaaaa", "First", "C")
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), q.selectAll().executeAsList().map { it.video_id })
        q.deleteAt(0)
        assertEquals(listOf(1L), q.selectAll().executeAsList().map { it.position })
        q.deleteAll()
        assertEquals(0, q.selectAll().executeAsList().size)
    }

    @Test
    fun ac28SponsorBlockCategoriesRoundTrip() {
        val q = db.sponsorBlockCategoryQueries
        q.setAction("sponsor", "skip")
        q.setAction("intro", "ask")
        q.setAction("sponsor", "show")
        assertEquals(
            listOf("intro" to "ask", "sponsor" to "show"),
            q.selectAll().executeAsList().map { it.category to it.action },
        )
        assertEquals("show", q.selectAction("sponsor").executeAsOne())
        assertFails { q.setAction("outro", "explode") }
    }
}
