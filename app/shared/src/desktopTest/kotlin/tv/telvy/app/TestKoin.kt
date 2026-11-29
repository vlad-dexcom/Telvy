package tv.telvy.app

import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.testing.InMemorySecureStorage
import java.io.File

/** Test replacements for everything that would touch the user's real keyring and data directory. */
internal fun testModule(dir: File): Module = module {
    single { AppInfo(versionName = "1.2.3", distribution = Distribution.Desktop, isDebug = false) }
    single<SecureStorage> { InMemorySecureStorage() }
    single { DatabaseDriverFactory(File(dir, "telvy.db")) }
    single { SettingsPath(File(dir, "telvy.preferences_pb").toOkioPath()) }
}
