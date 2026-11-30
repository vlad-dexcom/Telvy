package tv.telvy.app

import coil3.ImageLoader
import okio.Path.Companion.toOkioPath
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.app.voice.AndroidVoiceInput
import tv.telvy.app.voice.VoiceActivityHolder
import tv.telvy.core.database.DatabaseDriverFactory
import tv.telvy.core.security.PlatformSecureStorage
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.ui.createTelvyImageLoader
import tv.telvy.feature.search.voice.VoiceInput
import java.io.File

public actual fun platformModule(): Module = module {
    single {
        // The device locale, not Locale.getDefault() (MainActivity sets that to the app language).
        val system = UiLanguageCache.systemLocale()
        ContentLocale.of(UiLanguageCache.read(androidContext()), system.language, system.country)
    }
    single<SecureStorage> { PlatformSecureStorage(androidContext()) }
    // voice-search §3.8: creating these creates no SpeechRecognizer and touches no microphone.
    single { VoiceActivityHolder() }
    single<VoiceInput> { AndroidVoiceInput(androidContext(), get()) }
    single { DatabaseDriverFactory(androidContext()) }
    single { SettingsPath(File(androidContext().filesDir, "datastore/telvy.preferences_pb").toOkioPath()) }
    single<ImageLoader> {
        createTelvyImageLoader(
            context = androidContext(),
            httpClient = get(ImageHttpClient),
            diskCacheDir = File(androidContext().cacheDir, "images").toOkioPath(),
            policy = thirdPartyImagePolicy(get(), get(AppScope)),
        )
    } onClose { it?.shutdown() }
}
