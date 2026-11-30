package tv.telvy.app

import coil3.ImageLoader
import coil3.PlatformContext
import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.common.AppDirectories
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.PlatformSecureStorage
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.ui.createTelvyImageLoader
import tv.telvy.feature.search.voice.NoVoiceInput
import tv.telvy.feature.search.voice.VoiceInput

public actual fun platformModule(): Module = module {
    single<SecureStorage> { PlatformSecureStorage("tv.telvy.desktop") }
    // voice-search §7 decision 6: no speech input on Desktop.
    single<VoiceInput> { NoVoiceInput }
    single { DatabaseDriverFactory(AppDirectories.dataDir.resolve("telvy.db").toFile()) }
    single { SettingsPath(AppDirectories.dataDir.resolve("telvy.preferences_pb").toOkioPath()) }
    single<ImageLoader> {
        createTelvyImageLoader(
            context = PlatformContext.INSTANCE,
            httpClient = get(ImageHttpClient),
            diskCacheDir = AppDirectories.cacheDir.resolve("images").toOkioPath(),
            policy = thirdPartyImagePolicy(get(), get(AppScope)),
        )
    } onClose { it?.shutdown() }
}
