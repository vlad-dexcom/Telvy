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

    /** third-party AC-30: §3.7 keys have their names and defaults and pass the secret-name guard. */
    @Test
    fun ac30ThirdPartyKeysHaveSpecNamesAndDefaults() {
        val expected = listOf(
            AppSettings.SponsorBlockEnabled to ("sponsorblock_enabled" to true),
            AppSettings.SponsorBlockSendViews to ("sponsorblock_send_views" to false),
            AppSettings.ReturnDislikeEnabled to ("return_dislike_enabled" to false),
            AppSettings.DeArrowEnabled to ("dearrow_enabled" to false),
            AppSettings.DeArrowThumbnailsEnabled to ("dearrow_thumbnails_enabled" to false),
        )
        expected.forEach { (key, nameAndDefault) ->
            assertEquals(nameAndDefault.first, key.name)
            assertEquals(nameAndDefault.second, key.default)
            assertEquals(false, looksSecret(key.name), key.name)
        }
    }

    /** library AC-3: `record_watch_history`, default true, passes the secret-name guard. */
    @Test
    fun libraryAc3RecordWatchHistoryKey() {
        assertEquals("record_watch_history", AppSettings.RecordWatchHistory.name)
        assertEquals(true, AppSettings.RecordWatchHistory.default)
        assertEquals(false, looksSecret(AppSettings.RecordWatchHistory.name))
    }
}
