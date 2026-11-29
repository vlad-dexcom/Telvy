package tv.telvy.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.LicensesRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SettingsSectionRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.feature.search.SearchHistoryRepository
import tv.telvy.feature.settings.LicenseCatalog
import tv.telvy.feature.settings.SearchHistoryCleaner
import tv.telvy.feature.settings.SettingsDistribution
import tv.telvy.feature.settings.SettingsViewModel
import java.nio.file.Files
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Suppress("InjectDispatcher") // Unconfined: the catalog's parsing runs inline in these tests.
class SettingsWiringTest {
    private val dir = Files.createTempDirectory("telvy-settings").toFile()

    @AfterTest
    fun tearDown() {
        stopKoin()
        dir.deleteRecursively()
    }

    /** settings-feature AC-16: the bound cleaner empties the search-history table (SQLite database in a temp dir). */
    @Test
    fun ac16CleanerClearsSearchHistoryTable() = runBlocking {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val repository = koin.get<SearchHistoryRepository>()
        repository.add("cats")
        repository.add("dogs")
        assertEquals(2, repository.observe().first().size)
        koin.get<SearchHistoryCleaner>().clear()
        assertTrue(repository.observe().first().isEmpty())
    }

    /** The view model resolves with the Desktop environment (no AFR, software decoding configurable, updates on). */
    @Test
    fun viewModelResolves() {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val about = koin.get<SettingsViewModel>().state.value.about
        assertEquals(SettingsDistribution.Desktop, about.distribution)
        assertEquals("1.2.3", about.versionName)
        assertTrue(about.updatesSupported)
    }

    /** settings-feature AC-42: the Desktop catalog merges licenses-extra.json (mpv, FFmpeg); Android ones do not. */
    @Test
    fun ac42DesktopCatalogHasNativeLibraries() = runBlocking {
        val koin = startKoin { modules(appModules(testModule(dir))) }.koin
        val names = koin.get<LicenseCatalog>().entries().map { it.name }
        listOf("Telvy", "mpv", "FFmpeg", "Material Symbols (icon paths)").forEach { assertTrue(it in names, it) }
        val extraPath = "composeResources/tv.telvy.app.resources/files/licenses-extra.json"
        val extra = javaClass.classLoader.getResourceAsStream(extraPath)
            ?.use { it.readBytes() }
        val android = JsonLicenseCatalog({ null }, { extra }, "android", Dispatchers.Unconfined).entries()
            .map { it.name }
        assertTrue("Telvy" in android)
        assertFalse("mpv" in android || "FFmpeg" in android)
        val telvy = koin.get<LicenseCatalog>().entries().first { it.name == "Telvy" }
        assertEquals(listOf("GNU General Public License v3.0"), telvy.licenseNames)
        assertEquals("https://github.com/vlad-dexcom/Telvy", telvy.website)
    }

    /** The AboutLibraries JSON shape: names, versions, license names and texts. Broken input gives no entries. */
    @Test
    fun ac42ParsesAboutLibrariesJson() = runBlocking {
        val json = """
            {"libraries":[{"uniqueId":"com.squareup.okio:okio","artifactVersion":"3.18.2","name":"okio",
            "licenses":["Apache-2.0"]},{"uniqueId":"x:y","licenses":["custom"]}],
            "licenses":{"Apache-2.0":{"name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0",
            "content":"Apache text"}}}
        """.trimIndent().encodeToByteArray()
        val entries = JsonLicenseCatalog({ json }, { null }, "desktop", Dispatchers.Unconfined).entries()
        assertEquals(listOf("okio", "x:y"), entries.map { it.name })
        assertEquals("3.18.2", entries[0].version)
        assertEquals(listOf("Apache License 2.0"), entries[0].licenseNames)
        assertEquals("Apache text", entries[0].licenseText)
        assertEquals(listOf("custom"), entries[1].licenseNames)
        val brokenJson = "{not json".encodeToByteArray()
        val broken = JsonLicenseCatalog({ brokenJson }, { null }, "desktop", Dispatchers.Unconfined)
        assertTrue(broken.entries().isEmpty())
    }
}

/** settings-feature AC-44: TelvyApp registers SettingsRoute, SettingsSectionRoute and LicensesRoute. */
@OptIn(ExperimentalTestApi::class)
class TelvyAppSettingsUiTest : TelvyAppUiTest() {
    private val previous = Locale.getDefault()

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previous)

    @Test
    fun ac44SettingsRoutesAreRegistered() = runComposeUiTest {
        Locale.setDefault(Locale.ENGLISH)
        start()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        runOnIdle { nav.navigate(SettingsRoute) }
        waitForIdle()
        onNodeWithTag("settings_two_panes").assertExists()
        runOnIdle { nav.navigate(SettingsSectionRoute("Privacy")) }
        waitForIdle()
        onNodeWithTag("settings_back").assertExists()
        onNodeWithTag("settings_row_sponsorblock").assertExists()
        // An invalid section shows the section list.
        runOnIdle { nav.navigate(SettingsSectionRoute("NoSuchSection")) }
        waitForIdle()
        onNodeWithTag("settings_section_list").assertExists()
        onNodeWithTag("settings_back").assertDoesNotExist()
        runOnIdle { nav.navigate(LicensesRoute) }
        waitForIdle()
        onNodeWithTag("licenses_screen").assertExists()
        onNodeWithText("Open-source licenses").assertExists()
    }

    /** Settings opens no network client (§5 row 3.1): only the account state and the local database. */
    @Test
    fun settingsCreatesNoHttpClient() = runComposeUiTest {
        val created = mutableListOf<String>()
        start(module { single<HttpClient> { created.add("HttpClient").let { error("no HttpClient") } } })
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        item(TopLevelDestination.Settings).performClick()
        waitForIdle()
        onNodeWithTag("settings_two_panes").assertExists()
        assertEquals(emptyList(), created)
    }
}
