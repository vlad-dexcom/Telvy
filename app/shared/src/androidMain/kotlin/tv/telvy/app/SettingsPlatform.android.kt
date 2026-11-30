package tv.telvy.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import kotlinx.coroutines.withContext
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.settings.BackupFileGateway
import tv.telvy.feature.settings.SafBackupFileGateway
import tv.telvy.feature.settings.UiLanguageApplier
import java.util.Locale

internal actual fun licensePlatform(): String = "android"

internal actual fun settingsPlatformModule(): Module = module {
    factory<BackupFileGateway> { SafBackupFileGateway(androidContext()) }
    single<UiLanguageApplier> { AndroidUiLanguageApplier(androidContext(), get(), get()) }
    single {
        val koin = getKoin()
        val isTv = androidContext().isTelevision()
        SettingsPlatform(
            afrSupported = { isTv && koin.get<PlayerEngine>().frameRateController.isSupported },
            softwareDecodingConfigurable = !isTv,
        )
    }
    single<GeneratedLicenses> { GeneratedLicenses { null } }
}

internal fun Context.isTelevision(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)

/**
 * The app language for `MainActivity.attachBaseContext` (settings-feature §3.7): a tiny private SharedPreferences
 * copy of `AppSettings.UiLanguage`, written by [AndroidUiLanguageApplier], so no DataStore read blocks startup.
 */
public object UiLanguageCache {
    private const val FILE = "ui_language"
    private const val KEY = "ui_language"
    private val SupportedTags = setOf("en", "ru")

    /** "" = system language; anything but a supported tag also means system. */
    public fun read(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
            .takeIf { it in SupportedTags }.orEmpty()

    // Synchronous on purpose: the activity is recreated right after and must read the new value.
    @SuppressLint("ApplySharedPref", "UseKtx")
    public fun write(context: Context, tag: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, tag).commit()
    }

    /** The device language and country, unaffected by [wrap] (it changes `Locale.getDefault()`). */
    public fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0] ?: Locale.getDefault()

    /**
     * [base] with the stored language applied (unchanged for the system language). Compose resources and
     * `displayLanguageName` read the process default locale, so it is set too: the stored language in the system
     * country, or back to the system locale.
     */
    // :app:android disables the bundle language split (it ships every language), which this library cannot see.
    @SuppressLint("AppBundleLocaleChanges")
    public fun wrap(base: Context): Context {
        val tag = read(base)
        val system = systemLocale()
        if (tag.isEmpty()) {
            Locale.setDefault(system)
            return base
        }
        val region = system.country.takeIf { it.length == 2 }.orEmpty()
        val locale = Locale.Builder().setLanguage(tag).setRegion(region).build()
        Locale.setDefault(locale)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(locale)
        return base.createConfigurationContext(configuration)
    }
}

/** Stores the cached language and recreates the activity, so the change is visible at once (returns true). */
internal class AndroidUiLanguageApplier(
    private val context: Context,
    private val holder: PlayerActivityHolder,
    private val dispatchers: DispatcherProvider,
) : UiLanguageApplier {
    override suspend fun apply(languageTag: String): Boolean {
        val changed = withContext(dispatchers.io) {
            (UiLanguageCache.read(context) != languageTag).also { if (it) UiLanguageCache.write(context, languageTag) }
        }
        if (!changed) return true
        withContext(dispatchers.main) { holder.currentActivity?.recreate() }
        return true
    }
}
