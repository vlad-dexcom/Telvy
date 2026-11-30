package tv.telvy.feature.settings

import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RegistryCompletenessTest {
    /** Keys deliberately not editable in Settings. Empty in this task (AC-2). */
    private val notEditableHere: Set<String> = emptySet()

    /**
     * AC-2: every key declared on AppSettings is in AppSettings.all (reflection over the getters), and every key of
     * AppSettings.all is in SettingsRegistry or in [notEditableHere].
     */
    @Test
    fun ac2EveryAppSettingsKeyIsListedAndRegistered() {
        val declared = AppSettings::class.java.declaredMethods
            .filter { it.parameterCount == 0 && SettingKey::class.java.isAssignableFrom(it.returnType) }
            .map { it.invoke(AppSettings) as SettingKey<*> }
        assertTrue(declared.size >= 22, "found ${declared.size} keys")
        val all = AppSettings.all
        assertEquals(declared.size, all.size)
        declared.forEach { key -> assertTrue(all.any { it === key }, "${key.name} missing from AppSettings.all") }
        assertEquals(all.size, all.map { it.name }.toSet().size, "duplicate names")
        all.forEach { key ->
            val registered = SettingsRegistry.entries.any { it.key === key }
            assertTrue(registered || key.name in notEditableHere, "${key.name} is neither registered nor excluded")
        }
    }

    /** voice-search AC-26: TvGlobalSearchEnabled is registered, exportable, any Boolean is valid. */
    @Test
    fun voiceSearchAc26TvGlobalSearchIsExportableBoolean() {
        @Suppress("UNCHECKED_CAST")
        val entry = SettingsRegistry.entryOf(AppSettings.TvGlobalSearchEnabled) as SettingsRegistry.Entry<Boolean>
        assertTrue(entry.exportable)
        assertTrue(entry.validate(true) && entry.validate(false))
        assertTrue(SettingsRegistry.exportable().any { it.key === AppSettings.TvGlobalSearchEnabled })
    }
}
