package tv.telvy.feature.settings

import tv.telvy.core.model.VideoCodec
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import kotlin.math.abs
import kotlin.math.roundToInt

/** Allow-list of what the feature edits and exports (§3.6). Anything else is never exported and rejected on import. */
public object SettingsRegistry {
    public class Entry<T>(
        public val key: SettingKey<T>,
        public val exportable: Boolean,
        public val validate: (T) -> Boolean,
    )

    /** Values of the quality row; 0 = Auto (no cap). */
    internal val MaxHeights: List<Int> = listOf(0, 144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)

    /** Values of the codec row; "" = Auto. "auto" is also accepted (same meaning). */
    internal val Codecs: List<String> = listOf("") + VideoCodec.entries.map { it.name }

    /** Values of the speed row (AC-7); any multiple of 0.05 in 0.25..4 is valid. */
    internal val Speeds: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

    /** Values of the AFR pause row: 0–5 s in 0.5 s steps. */
    internal val AfrPauses: List<Int> = (0..AfrPauseMaxMs step AfrPauseStepMs).toList()

    /** Values of the software-decoding row. */
    internal val SoftwareDecodingModes: List<String> = listOf("auto", "on", "off")

    /** Values of the language section: "" = System. */
    internal val UiLanguages: List<String> = listOf("", "en", "ru")

    /** Languages offered for audio and subtitles (BCP-47), after "Default"/"Off" (AC-7). */
    internal val ContentLanguages: List<String> = listOf(
        "en", "ru", "uk", "be", "kk", "de", "fr", "es", "pt", "it", "pl", "tr", "ja", "ko", "zh", "hi", "ar",
    )

    private val BooleanValid: (Boolean) -> Boolean = { true }
    private val LanguageTag = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}")
    private val LanguageValid: (String) -> Boolean = { it.isEmpty() || (it.length <= 35 && LanguageTag.matches(it)) }

    public val entries: List<Entry<*>> = listOf(
        Entry(AppSettings.PreferredMaxHeight, exportable = true) { it in MaxHeights },
        Entry(AppSettings.PreferredCodec, exportable = true) { it == "auto" || it in Codecs },
        Entry(AppSettings.PlaybackSpeed, exportable = true, validate = ::isValidSpeed),
        Entry(AppSettings.PreferredAudioLanguage, exportable = true, validate = LanguageValid),
        Entry(AppSettings.SubtitleLanguage, exportable = true, validate = LanguageValid),
        Entry(AppSettings.SoftwareDecoding, exportable = true) { it in SoftwareDecodingModes },
        Entry(AppSettings.AfrEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.AfrPauseMs, exportable = true) { it in AfrPauses },
        Entry(AppSettings.AutoplayNext, exportable = true, validate = BooleanValid),
        Entry(AppSettings.SearchSuggestionsEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.SearchHistoryEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.TvGlobalSearchEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.SponsorBlockEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.SponsorBlockSendViews, exportable = true, validate = BooleanValid),
        Entry(AppSettings.ReturnDislikeEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.DeArrowEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.DeArrowThumbnailsEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.BotGuardEnabled, exportable = true, validate = BooleanValid),
        Entry(AppSettings.RecordWatchHistory, exportable = true, validate = BooleanValid),
        Entry(AppSettings.UiLanguage, exportable = true) { it in UiLanguages },
        Entry(AppSettings.UpdateAutoCheck, exportable = true, validate = BooleanValid),
        // Consent is given per device (plan §3.9): edited here, never exported or imported.
        Entry(AppSettings.CrashReportingEnabled, exportable = false, validate = BooleanValid),
        Entry(AppSettings.LocalCrashLogsEnabled, exportable = false, validate = BooleanValid),
        // remote-control §3.11: a backup must never switch on a network listener.
        Entry(AppSettings.RemoteControlEnabled, exportable = false, validate = BooleanValid),
        Entry(AppSettings.RemoteDiscoveryEnabled, exportable = false, validate = BooleanValid),
    )

    public fun exportable(): List<Entry<*>> = entries.filter { it.exportable }

    /** The entry of exactly [key] (the same object), or null. */
    internal fun entryOf(key: SettingKey<*>): Entry<*>? = entries.firstOrNull { it.key === key }

    internal fun entryNamed(name: String): Entry<*>? = entries.firstOrNull { it.key.name == name }

    private fun isValidSpeed(speed: Float): Boolean {
        if (!speed.isFinite() || speed < MIN_SPEED || speed > MAX_SPEED) return false
        val steps = speed / SPEED_STEP
        return abs(steps - steps.roundToInt()) < SPEED_TOLERANCE
    }

    private const val MIN_SPEED = 0.25f
    private const val MAX_SPEED = 4f
    private const val SPEED_STEP = 0.05f
    private const val SPEED_TOLERANCE = 0.001f
}

private const val AfrPauseMaxMs = 5000
private const val AfrPauseStepMs = 500

/** [value] if it is a valid value of [entry], else the key default (AC-7: a stored invalid value shows the default). */
@Suppress("UNCHECKED_CAST")
internal fun <T> SettingsRegistry.Entry<T>.effective(value: Any?): T =
    (value as? T)?.takeIf { runCatching { validate(it) }.getOrDefault(false) } ?: key.default

/** Type-checked validation of an untyped [value]. */
@Suppress("UNCHECKED_CAST")
internal fun SettingsRegistry.Entry<*>.accepts(value: Any): Boolean {
    val typed = when (key) {
        is SettingKey.BooleanKey -> value is Boolean
        is SettingKey.IntKey -> value is Int
        is SettingKey.FloatKey -> value is Float
        is SettingKey.StringKey -> value is String
    }
    return typed && (this as SettingsRegistry.Entry<Any>).validate(value)
}
