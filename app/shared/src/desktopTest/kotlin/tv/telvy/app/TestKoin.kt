package tv.telvy.app

import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.io.File

/**
 * Test replacements for everything that would touch the user's real keyring and data directory, plus the
 * `UpdateService` the app modules bind (the updater is never contacted in tests), and a fake `YouTubeSource` (NewPipe
 * is never initialised or contacted).
 */
internal fun testModule(
    dir: File,
    fakeYouTube: Boolean = true,
    contentLocale: ContentLocale = ContentLocale("en", "US"),
): Module = module {
    single { AppInfo(versionName = "1.2.3", distribution = Distribution.Desktop, isDebug = false) }
    single<SecureStorage> { InMemorySecureStorage() }
    single { DatabaseDriverFactory(File(dir, "telvy.db")) }
    single { SettingsPath(File(dir, "telvy.preferences_pb").toOkioPath()) }
    single<UpdateService> { UpdateService.Disabled }
    single { contentLocale }
    if (fakeYouTube) single<YouTubeSource> { FakeYouTubeSource() }
}
