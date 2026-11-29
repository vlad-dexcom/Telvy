package tv.telvy.core.database

import app.cash.sqldelight.db.SqlDriver

/** Creates the platform SQLite driver for `TelvyDatabase` (schema created/migrated on open). */
public expect class DatabaseDriverFactory {
    public fun create(): SqlDriver
}

public fun createDatabase(driver: SqlDriver): TelvyDatabase = TelvyDatabase(driver)
