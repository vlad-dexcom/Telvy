package tv.telvy.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import tv.telvy.app.resources.Res
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.NoCrashReporting
import tv.telvy.feature.search.SearchHistoryRepository
import tv.telvy.feature.settings.LicenseCatalog
import tv.telvy.feature.settings.LicenseEntry
import tv.telvy.feature.settings.SearchHistoryCleaner
import tv.telvy.feature.settings.SettingsBackup
import tv.telvy.feature.settings.SettingsDistribution
import tv.telvy.feature.settings.SettingsEnvironment
import tv.telvy.feature.settings.SettingsViewModel

/**
 * Language and country of YouTube content (settings-feature §3.7, §7 Q2): the effective app language and the
 * original system country, passed explicitly instead of reading `Locale.getDefault()`.
 */
public data class ContentLocale(val language: String, val country: String) {
    public companion object {
        /** [uiLanguage] "" = the system language. */
        public fun of(uiLanguage: String, systemLanguage: String, systemCountry: String): ContentLocale =
            ContentLocale(uiLanguage.ifEmpty { systemLanguage }, systemCountry)
    }
}

/** Platform facts for [SettingsEnvironment] that `AppInfo` does not carry (bound by [settingsPlatformModule]). */
internal class SettingsPlatform(val afrSupported: () -> Boolean, val softwareDecodingConfigurable: Boolean)

/** Reads the variant's generated AboutLibraries JSON; bound by the app modules (Android: res/raw). */
public fun interface GeneratedLicenses {
    public suspend fun read(): ByteArray?
}

/**
 * Settings bindings: platform pieces ([settingsPlatformModule]: BackupFileGateway, UiLanguageApplier,
 * SettingsPlatform, GeneratedLicenses default), the search-history cleaner (AC-16), the license catalog and the
 * view model. `CrashLogActions` is optional (bound by the Desktop app only).
 */
public val settingsModule: Module = module {
    includes(settingsPlatformModule())
    single<SearchHistoryCleaner> {
        val repository = get<SearchHistoryRepository>()
        SearchHistoryCleaner { repository.clear() }
    }
    single { SettingsBackup() }
    single<LicenseCatalog> {
        JsonLicenseCatalog(
            generated = get<GeneratedLicenses>(),
            extra = { Res.readBytes(LicensesExtra) },
            platform = licensePlatform(),
            io = get<DispatcherProvider>().io,
        )
    }
    viewModel {
        val info = get<AppInfo>()
        val platform = get<SettingsPlatform>()
        SettingsViewModel(
            settings = get(),
            auth = get(),
            sponsorBlockCategories = get(),
            crash = getOrNull<CrashReporting>() ?: NoCrashReporting,
            crashLogs = getOrNull(),
            environment = SettingsEnvironment(
                versionName = info.versionName,
                distribution = when (info.distribution) {
                    Distribution.Full -> SettingsDistribution.AndroidFull
                    Distribution.Foss -> SettingsDistribution.AndroidFoss
                    Distribution.Desktop -> SettingsDistribution.Desktop
                },
                updatesSupported = info.distribution != Distribution.Foss,
                afrSupported = platform.afrSupported(),
                softwareDecodingConfigurable = platform.softwareDecodingConfigurable,
            ),
            searchHistory = get(),
            language = get(),
            backup = get(),
            files = get(),
            dispatchers = get(),
            // remote-control §3.11: bound on receivers only (remoteModule).
            remotePairing = getOrNull(),
            // remote-sender §3.11: bound on phones only (remoteSenderModule).
            linkedTvs = getOrNull(),
        )
    }
}

internal const val LicensesExtra = "files/licenses-extra.json"

/** BackupFileGateway (factory), UiLanguageApplier, SettingsPlatform, a default GeneratedLicenses, ContentLocale. */
internal expect fun settingsPlatformModule(): Module

/** "android" or "desktop": filters the `platforms` of licenses-extra.json entries. */
internal expect fun licensePlatform(): String

/**
 * [LicenseCatalog] over the AboutLibraries JSON of the variant plus licenses-extra.json (entries for this platform),
 * parsed off the main thread. Unreadable sources contribute nothing.
 */
internal class JsonLicenseCatalog(
    private val generated: GeneratedLicenses,
    private val extra: suspend () -> ByteArray?,
    private val platform: String,
    private val io: CoroutineDispatcher,
) : LicenseCatalog {
    override suspend fun entries(): List<LicenseEntry> = withContext(io) {
        parse(safely { generated.read() }) + parse(safely { extra() })
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun safely(read: suspend () -> ByteArray?): ByteArray? = try {
        read()
    } catch (e: Exception) {
        Log.w(Tag) { "license source unreadable: ${e::class.simpleName}" }
        null
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun parse(bytes: ByteArray?): List<LicenseEntry> {
        if (bytes == null) return emptyList()
        return try {
            val root = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
            val licenses = root["licenses"] as? JsonObject ?: JsonObject(emptyMap())
            (root["libraries"] as? JsonArray).orEmpty().mapNotNull { element ->
                val library = element as? JsonObject ?: return@mapNotNull null
                val platforms = (library["platforms"] as? JsonArray)?.mapNotNull { it.text() }
                if (platforms != null && platform !in platforms) return@mapNotNull null
                val ids = (library["licenses"] as? JsonArray).orEmpty().mapNotNull { it.text() }
                val known = ids.mapNotNull { licenses[it] as? JsonObject }
                LicenseEntry(
                    name = library["name"].text() ?: library["uniqueId"].text() ?: return@mapNotNull null,
                    version = library["artifactVersion"].text(),
                    licenseNames = ids.map { id -> (licenses[id] as? JsonObject)?.get("name").text() ?: id },
                    licenseText = known.mapNotNull { it["content"].text() }.joinToString("\n\n").ifEmpty { null },
                    website = library["website"].text() ?: known.firstNotNullOfOrNull { it["url"].text() },
                )
            }
        } catch (e: Exception) {
            Log.w(Tag) { "license metadata unreadable: ${e::class.simpleName}" }
            emptyList()
        }
    }

    private fun kotlinx.serialization.json.JsonElement?.text(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

    private companion object {
        const val Tag = "Licenses"
    }
}
