package tv.telvy.app

import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.AppDirectories
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.PlatformSecureStorage
import tv.telvy.core.security.SecureStorage

public actual fun platformModule(): Module = module {
    single<SecureStorage> { PlatformSecureStorage("tv.telvy.desktop") }
    single { DatabaseDriverFactory(AppDirectories.dataDir.resolve("telvy.db").toFile()) }
    single { SettingsPath(AppDirectories.dataDir.resolve("telvy.preferences_pb").toOkioPath()) }
}
