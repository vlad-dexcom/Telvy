package tv.telvy.app

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.feature.settings.BackupFileGateway
import tv.telvy.feature.settings.DesktopBackupFileGateway
import tv.telvy.feature.settings.UiLanguageApplier

internal actual fun licensePlatform(): String = "desktop"

/** The generated license metadata packaged by :app:desktop (classpath resource). */
internal const val DesktopLicensesResource = "/aboutlibraries.json"

internal actual fun settingsPlatformModule(): Module = module {
    factory<BackupFileGateway> { DesktopBackupFileGateway() }
    // Desktop applies the language at the next start (§3.7): main() sets the default locale before composition.
    single<UiLanguageApplier> { NextStartUiLanguageApplier }
    single { SettingsPlatform(afrSupported = { false }, softwareDecodingConfigurable = true) }
    single<GeneratedLicenses> {
        GeneratedLicenses {
            ContentLocale::class.java.getResourceAsStream(DesktopLicensesResource)?.use { it.readBytes() }
        }
    }
}

/** The stored UiLanguage is read by main() on the next start; nothing changes now. */
internal object NextStartUiLanguageApplier : UiLanguageApplier {
    override suspend fun apply(languageTag: String): Boolean = false
}
