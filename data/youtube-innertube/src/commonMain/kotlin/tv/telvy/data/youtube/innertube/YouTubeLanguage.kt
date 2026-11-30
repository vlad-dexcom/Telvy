package tv.telvy.data.youtube.innertube

/**
 * Maps a BCP-47 tag to an InnerTube `hl`. YouTube accepts only its own language list: a plain language ("ru", "de")
 * or one of a few regional variants. Any other `<language>-<region>` combination (e.g. "ru-US", the app language in
 * the system country) is rejected with HTTP 400 INVALID_ARGUMENT for every request.
 */
internal fun youTubeHl(languageTag: String): String {
    val parts = languageTag.replace('_', '-').split('-').filter { it.isNotEmpty() }
    val language = parts.firstOrNull()?.lowercase()?.takeIf { it.length in 2..3 && it.all(Char::isLetter) }
        ?.let { LegacyCodes[it] ?: it }
        ?.takeUnless { it == "und" }
        ?: return DEFAULT_HL
    // Script or region subtags after the language, e.g. "sr-Latn", "zh-Hant-TW", "es-419".
    val subtags = parts.drop(1).map {
        if (it.length == SCRIPT_LENGTH) it.lowercase().replaceFirstChar(Char::uppercase) else it.uppercase()
    }
    subtags.forEach { subtag -> "$language-$subtag".takeIf { it in RegionalVariants }?.let { return it } }
    return when (language) {
        "zh" -> if ("Hant" in subtags || subtags.any { it == "TW" || it == "MO" }) "zh-TW" else "zh-CN"
        else -> language
    }
}

private const val DEFAULT_HL = "en"
private const val SCRIPT_LENGTH = 4

/** Regional `hl` values YouTube offers in its language picker. */
private val RegionalVariants = setOf(
    "en-GB", "en-IN", "es-419", "es-US", "fr-CA", "pt-PT", "pt-BR", "sr-Latn", "zh-CN", "zh-HK", "zh-TW",
)

/** ISO 639 codes whose YouTube `hl` differs. */
private val LegacyCodes = mapOf("he" to "iw", "in" to "id", "nb" to "no", "nn" to "no", "tl" to "fil", "ji" to "yi")
