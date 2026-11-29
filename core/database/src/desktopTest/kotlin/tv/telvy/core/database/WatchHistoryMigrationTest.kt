package tv.telvy.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals

/** Spec library §3.3, AC-4: schema 1 → 2 recreates watch_history and keeps the other tables' rows. */
class WatchHistoryMigrationTest {
    private val v1Schema = File("src/commonMain/sqldelight/databases/1.db")

    @Test
    fun libraryAc4MigrationReplacesWatchHistoryAndKeepsOtherRows() {
        val dir = Files.createTempDirectory("db-migration")
        try {
            val file = dir.resolve("telvy.db").toFile()
            v1Schema.copyTo(file)
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}", Properties()).use { driver ->
                driver.exec("INSERT INTO watch_history VALUES ('dQw4w9WgXcQ', 'Old', 'C', 1000, 2000, 1)")
                driver.exec("INSERT INTO search_history VALUES ('cats', 5)")
                driver.exec("INSERT INTO queue_item VALUES (0, 'aaaaaaaaaaa', 'Queued', 'C')")
                driver.exec("INSERT INTO sponsorblock_category VALUES ('sponsor', 'skip')")
                driver.exec("PRAGMA user_version = 1")
            }

            // The production drivers migrate on open from PRAGMA user_version.
            DatabaseDriverFactory(file).create().use { driver ->
                assertEquals(2L, driver.longQuery("PRAGMA user_version"))
                assertEquals(0L, driver.longQuery("SELECT COUNT(*) FROM watch_history"))
                assertEquals(
                    "owner video_id title channel_id channel_name position_ms duration_ms updated_at_ms".split(" "),
                    driver.strings("SELECT name FROM pragma_table_info('watch_history') ORDER BY cid"),
                )
                assertEquals(
                    listOf("watch_history_owner_updated"),
                    driver.strings(
                        "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'watch_history' " +
                            "AND name NOT LIKE 'sqlite_autoindex%'",
                    ),
                )
                val db = createDatabase(driver)
                assertEquals(listOf("cats"), db.searchHistoryQueries.selectRecent(10).executeAsList())
                assertEquals(listOf("Queued"), db.queueQueries.selectAll().executeAsList().map { it.title })
                assertEquals("skip", db.sponsorBlockCategoryQueries.selectAction("sponsor").executeAsOne())
                db.watchHistoryQueries.upsert("guest", "dQw4w9WgXcQ", "T", "UCuAXFkgsw1L7xaCfnd5JJOw", "C", 1, 2, 3)
                assertEquals(1L, driver.longQuery("SELECT COUNT(*) FROM watch_history"))
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun SqlDriver.exec(sql: String) {
        execute(null, sql, 0)
    }

    private fun SqlDriver.longQuery(sql: String): Long =
        executeQuery(
            null,
            sql,
            { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getLong(0)!!)
            },
            0,
        ).value

    private fun SqlDriver.strings(sql: String): List<String> = executeQuery(
        null,
        sql,
        { cursor ->
            val out = mutableListOf<String>()
            while (cursor.next().value) out += cursor.getString(0)!!
            QueryResult.Value(out)
        },
        0,
    ).value
}
