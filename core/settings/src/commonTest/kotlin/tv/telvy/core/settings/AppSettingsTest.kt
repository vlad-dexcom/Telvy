package tv.telvy.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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

    /** remote-control AC-1: off by default, discovery on by default, both listed in AppSettings.all. */
    @Test
    fun remoteControlAc1KeysHaveSpecNamesAndDefaults() {
        assertEquals("remote_control_enabled", AppSettings.RemoteControlEnabled.name)
        assertEquals(false, AppSettings.RemoteControlEnabled.default)
        assertEquals("remote_discovery_enabled", AppSettings.RemoteDiscoveryEnabled.name)
        assertEquals(true, AppSettings.RemoteDiscoveryEnabled.default)
        assertEquals(true, AppSettings.RemoteControlEnabled in AppSettings.all)
        assertEquals(true, AppSettings.RemoteDiscoveryEnabled in AppSettings.all)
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

    /** voice-search AC-26: `tv_global_search_enabled`, default true, listed in all, passes the secret-name guard. */
    @Test
    fun voiceSearchAc26TvGlobalSearchKey() {
        assertEquals("tv_global_search_enabled", AppSettings.TvGlobalSearchEnabled.name)
        assertEquals(true, AppSettings.TvGlobalSearchEnabled.default)
        assertEquals(false, looksSecret(AppSettings.TvGlobalSearchEnabled.name))
        assertEquals(true, AppSettings.all.any { it === AppSettings.TvGlobalSearchEnabled })
    }

    /** library AC-3: `record_watch_history`, default true, passes the secret-name guard. */
    @Test
    fun libraryAc3RecordWatchHistoryKey() {
        assertEquals("record_watch_history", AppSettings.RecordWatchHistory.name)
        assertEquals(true, AppSettings.RecordWatchHistory.default)
        assertEquals(false, looksSecret(AppSettings.RecordWatchHistory.name))
    }

    /** settings-feature AC-1: the §3.1 keys have their names and defaults and pass the secret-name guard. */
    @Test
    fun settingsAc1KeysHaveSpecNamesAndDefaults() {
        val expected = listOf(
            AppSettings.RecordWatchHistory to ("record_watch_history" to true),
            AppSettings.BotGuardEnabled to ("botguard_enabled" to true),
            AppSettings.UpdateAutoCheck to ("update_auto_check" to true),
            AppSettings.SoftwareDecoding to ("software_decoding" to "auto"),
            AppSettings.UiLanguage to ("ui_language" to ""),
        )
        expected.forEach { (key, nameAndDefault) ->
            assertEquals(nameAndDefault.first, key.name)
            assertEquals(nameAndDefault.second, key.default)
            assertEquals(false, looksSecret(key.name), key.name)
        }
    }

    /** settings-feature AC-4: the default [Settings.edit] applies changes in order, and none if the block throws. */
    @Test
    fun settingsAc4DefaultEditAppliesChangesInOrder() = runTest {
        val settings = RecordingSettings()
        settings.edit {
            this[AppSettings.PlaybackSpeed] = 1.5f
            reset(AppSettings.PreferredCodec)
            this[AppSettings.AutoplayNext] = false
        }
        val expected = listOf("set playback_speed=1.5", "reset preferred_codec", "set autoplay_next=false")
        assertEquals(expected, settings.calls)
        assertFailsWith<IllegalStateException> {
            settings.edit {
                this[AppSettings.PlaybackSpeed] = 2f
                error("boom")
            }
        }
        assertEquals(3, settings.calls.size)
    }

    private class RecordingSettings : Settings {
        val calls = mutableListOf<String>()

        override fun <T> observe(key: SettingKey<T>): Flow<T> = flowOf(key.default)

        override suspend fun <T> get(key: SettingKey<T>): T = key.default

        override suspend fun <T> set(key: SettingKey<T>, value: T) {
            calls += "set ${key.name}=$value"
        }

        override suspend fun reset(key: SettingKey<*>) {
            calls += "reset ${key.name}"
        }
    }
}
