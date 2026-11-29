package tv.telvy.app

import okio.Path.Companion.toOkioPath
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.PlatformSecureStorage
import tv.telvy.core.security.SecureStorage
import java.io.File

public actual fun platformModule(): Module = module {
    single<SecureStorage> { PlatformSecureStorage(androidContext()) }
    single { DatabaseDriverFactory(androidContext()) }
    single { SettingsPath(File(androidContext().filesDir, "datastore/telvy.preferences_pb").toOkioPath()) }
}
