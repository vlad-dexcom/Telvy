package tv.telvy.desktop

import tv.telvy.app.ContentLocale
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsStartupTest {
    private val previous = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    /**
     * settings-feature AC-22: with UiLanguage "en" and a ru-RU system, the startup function sets the default locale to
     * en-RU (main() calls it before the first composition) and returns content locale en/RU; "" keeps the system.
     */
    @Test
    fun ac22StartupLocale() {
        val system = Locale.forLanguageTag("ru-RU")
        Locale.setDefault(system)
        assertEquals(ContentLocale("en", "RU"), applyStartupLocale("en", system))
        assertEquals(Locale.forLanguageTag("en-RU"), Locale.getDefault())

        Locale.setDefault(system)
        assertEquals(ContentLocale("ru", "RU"), applyStartupLocale("", system))
        assertEquals(system, Locale.getDefault())

        Locale.setDefault(Locale.forLanguageTag("de-DE"))
        assertEquals(ContentLocale("ru", "DE"), applyStartupLocale("ru", Locale.forLanguageTag("de-DE")))
        assertEquals(Locale.forLanguageTag("ru-DE"), Locale.getDefault())

        // An unknown stored value is treated as "system".
        Locale.setDefault(system)
        assertEquals(ContentLocale("ru", "RU"), applyStartupLocale("xx", system))
        assertEquals(system, Locale.getDefault())
    }

    /** settings-feature AC-42: the Desktop app packages a non-empty generated licenses JSON. */
    @Test
    fun ac42DesktopPackagesGeneratedLicenses() {
        val json = javaClass.getResourceAsStream("/aboutlibraries.json")?.use { it.readBytes().decodeToString() }
        assertTrue(json != null && "\"libraries\"" in json && "kotlinx-coroutines" in json, "generated licenses")
    }
}
