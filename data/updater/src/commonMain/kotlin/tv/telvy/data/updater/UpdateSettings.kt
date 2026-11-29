package tv.telvy.data.updater

import tv.telvy.core.settings.SettingKey

/** `:core:settings` keys of the updater (non-secret). */
public object UpdateSettings {
    public val AutoCheck: SettingKey.BooleanKey = SettingKey.BooleanKey("update_auto_check", true)

    /** Epoch seconds of the last check that reached the network; empty = never. */
    public val LastCheckEpochSeconds: SettingKey.StringKey = SettingKey.StringKey("update_last_check", "")

    /** Highest verified manifest version (rollback guard, AC-10); empty = none yet. */
    public val HighestSeenVersion: SettingKey.StringKey = SettingKey.StringKey("update_highest_seen_version", "")

    /** Version the user chose to skip from the banner; empty = none. */
    public val SkippedVersion: SettingKey.StringKey = SettingKey.StringKey("update_skipped_version", "")
}
