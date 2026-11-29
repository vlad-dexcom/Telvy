package tv.telvy.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class AppSettingsTest {
    /** features-public AC-13: §3.3 keys have their names and defaults (construction passes the secret-name guard). */
    @Test
    fun ac13FeaturesPublicKeysHaveSpecNamesAndDefaults() {
        val expected = listOf(
            AppSettings.SearchSuggestionsEnabled to ("search_suggestions_enabled" to true),
            AppSettings.SearchHistoryEnabled to ("search_history_enabled" to true),
            AppSettings.PreferredMaxHeight to ("preferred_max_height" to 0),
            AppSettings.PreferredAudioLanguage to ("preferred_audio_language" to ""),
            AppSettings.SubtitleLanguage to ("subtitle_language" to ""),
            AppSettings.AfrEnabled to ("afr_enabled" to false),
            AppSettings.AfrPauseMs to ("afr_pause_ms" to 0),
            AppSettings.AutoplayNext to ("autoplay_next" to true),
        )
        expected.forEach { (key, nameAndDefault) ->
            assertEquals(nameAndDefault.first, key.name)
            assertEquals(nameAndDefault.second, key.default)
            assertEquals(false, looksSecret(key.name), key.name)
        }
    }
}
