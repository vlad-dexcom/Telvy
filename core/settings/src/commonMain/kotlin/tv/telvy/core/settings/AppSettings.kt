package tv.telvy.core.settings

/** Initial known keys; features add more. */
public object AppSettings {
    public val SponsorBlockEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("sponsorblock_enabled", true)
    public val ReturnDislikeEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("return_dislike_enabled", true)
    public val DeArrowEnabled: SettingKey.BooleanKey = SettingKey.BooleanKey("dearrow_enabled", true)
    public val PlaybackSpeed: SettingKey.FloatKey = SettingKey.FloatKey("playback_speed", 1.0f)

    /** One of `tv.telvy.core.model.VideoCodec` names, or empty for automatic selection. */
    public val PreferredCodec: SettingKey.StringKey = SettingKey.StringKey("preferred_codec", "")
}
