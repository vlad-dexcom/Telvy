package tv.telvy.data.updater

import tv.telvy.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertSame

class UpdateSettingsTest {
    /** settings-feature AC-1: one key object per name; the updater uses the shared settings key. */
    @Test
    fun settingsAc1AutoCheckIsTheSharedKey() {
        assertSame(AppSettings.UpdateAutoCheck, UpdateSettings.AutoCheck)
    }
}
