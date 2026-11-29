package tv.telvy.core.database

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

public actual class DatabaseDriverFactory(private val context: Context) {
    public actual fun create(): SqlDriver = AndroidSqliteDriver(TelvyDatabase.Schema, context, "telvy.db")
}
