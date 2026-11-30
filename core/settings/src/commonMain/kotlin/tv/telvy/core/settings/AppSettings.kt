package tv.telvy.core.settings

/** Initial known keys; features add more. */
public object AppSettings {
    /** third-party §3.7: SponsorBlock segment lookups by hash prefix. */
    public val SponsorBlockEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("sponsorblock_enabled", true)

    /** third-party §3.3.3: opt-in "viewed" ping; acts only while [SponsorBlockEnabled] is also true. */
    public val SponsorBlockSendViews: SettingKey.BooleanKey = SettingKey.BooleanKey("sponsorblock_send_views", false)

    /** third-party §3.4: Return YouTube Dislike; sends the full video ID, so it is opt-in. */
    public val ReturnDislikeEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("return_dislike_enabled", false)

    /** third-party §3.5: DeArrow titles (and thumbnail choice) by hash prefix; opt-in. */
    public val DeArrowEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("dearrow_enabled", false)

    /** third-party §3.5.2: rendered DeArrow frames; sends the full video ID. Acts only with [DeArrowEnabled]. */
    public val DeArrowThumbnailsEnabled: SettingKey.BooleanKey =
        SettingKey.BooleanKey("dearrow_thumbnails_enabled", false)
    public val PlaybackSpeed: SettingKey.FloatKey = SettingKey.FloatKey("playback_speed", 1.0f)

    /** One of `tv.telvy.core.model.VideoCodec` names, or empty for automatic selection. */
    public val PreferredCodec: SettingKey.StringKey = SettingKey.StringKey("preferred_codec", "")

    /** features-public §3.3: no suggestion requests when false. */
    public val SearchSuggestionsEnabled: SettingKey.BooleanKey =
        SettingKey.BooleanKey("search_suggestions_enabled", true)

    /** features-public §3.3: no search history is written when false; existing entries stay visible and clearable. */
    public val SearchHistoryEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("search_history_enabled", true)

    /**
     * voice-search §3.6: Telvy rows in Android TV system search. When false, GlobalSearchProvider returns no rows and
     * sends nothing to YouTube.
     */
    public val TvGlobalSearchEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("tv_global_search_enabled", true)

    /** Maximum video height for automatic quality; 0 = no cap. */
    public val PreferredMaxHeight: SettingKey.IntKey = SettingKey.IntKey("preferred_max_height", 0)

    /** BCP-47 language of the preferred audio track; empty = the track default. */
    public val PreferredAudioLanguage: SettingKey.StringKey = SettingKey.StringKey("preferred_audio_language", "")

    /** BCP-47 language of the subtitles to show; empty = off. */
    public val SubtitleLanguage: SettingKey.StringKey = SettingKey.StringKey("subtitle_language", "")

    /** Automatic display frame-rate switching (TV). */
    public val AfrEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("afr_enabled", false)

    /** Pause in milliseconds while the display switches its frame rate. */
    public val AfrPauseMs: SettingKey.IntKey = SettingKey.IntKey("afr_pause_ms", 0)

    /** "Up next" autoplay at the end of an item. */
    public val AutoplayNext: SettingKey.BooleanKey = SettingKey.BooleanKey("autoplay_next", true)

    /**
     * library §3.2: when false, playback writes no local `watch_history` row and reports nothing to the account's
     * YouTube history. Existing rows are still read for resume. The settings screen only renders the toggle.
     */
    public val RecordWatchHistory: SettingKey.BooleanKey = SettingKey.BooleanKey("record_watch_history", true)

    /** Android `full`: Crashlytics consent. Default false (opt-in, plan §3.9). */
    public val CrashReportingEnabled: SettingKey.BooleanKey =
        SettingKey.BooleanKey("crash_reporting_enabled", false)

    /** Desktop: local crash logs (never uploaded). Default true (crash-reporting §7 decision 2). */
    public val LocalCrashLogsEnabled: SettingKey.BooleanKey =
        SettingKey.BooleanKey("local_crash_logs_enabled", true)

    /** potoken §3.2/§7 decision 10. Same name and default as potoken's PoTokenSettings.BotGuardEnabled. */
    public val BotGuardEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("botguard_enabled", true)

    /** updater §7 decision 9. Same name and default as the former UpdateSettings.AutoCheck (stored values survive). */
    public val UpdateAutoCheck: SettingKey.BooleanKey = SettingKey.BooleanKey("update_auto_check", true)

    /** "auto" (engine default: off on TV, on elsewhere, player-api §7 decision 3), "on" or "off". */
    public val SoftwareDecoding: SettingKey.StringKey = SettingKey.StringKey("software_decoding", "auto")

    /** "" = system language; otherwise a language tag that has a values-<lang> directory ("en", "ru"). */
    public val UiLanguage: SettingKey.StringKey = SettingKey.StringKey("ui_language", "")

    /** remote-control §3.11: DIAL + Lounge remote control; off by default, never exported or imported (plan §3.12). */
    public val RemoteControlEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("remote_control_enabled", false)

    /** remote-control §3.11: DIAL/SSDP discovery on the LAN while remote control runs (not on Windows, §3.6). */
    public val RemoteDiscoveryEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("remote_discovery_enabled", true)

    /** Every key declared above, in declaration order. A JVM test keeps it complete (settings-feature AC-2). */
    public val all: List<SettingKey<*>> = listOf(
        SponsorBlockEnabled,
        SponsorBlockSendViews,
        ReturnDislikeEnabled,
        DeArrowEnabled,
        DeArrowThumbnailsEnabled,
        PlaybackSpeed,
        PreferredCodec,
        SearchSuggestionsEnabled,
        SearchHistoryEnabled,
        TvGlobalSearchEnabled,
        PreferredMaxHeight,
        PreferredAudioLanguage,
        SubtitleLanguage,
        AfrEnabled,
        AfrPauseMs,
        AutoplayNext,
        RecordWatchHistory,
        CrashReportingEnabled,
        LocalCrashLogsEnabled,
        BotGuardEnabled,
        UpdateAutoCheck,
        SoftwareDecoding,
        UiLanguage,
        RemoteControlEnabled,
        RemoteDiscoveryEnabled,
    )
}
