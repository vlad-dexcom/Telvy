package tv.telvy.core.database

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.util.Properties

public actual class DatabaseDriverFactory(private val file: File) {
    /** Creates the parent directory if needed; the schema is created or migrated via `PRAGMA user_version`. */
    public actual fun create(): SqlDriver {
        file.absoluteFile.parentFile?.mkdirs()
        return JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}", Properties(), TelvyDatabase.Schema)
    }
}
