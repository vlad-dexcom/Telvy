package tv.telvy.core.ui

import java.util.Locale

public actual fun displayLanguageName(tag: String, uiLanguage: String): String {
    val locale = Locale.forLanguageTag(tag)
    val ui = Locale.forLanguageTag(uiLanguage)
    val name = locale.getDisplayName(ui)
    // An unknown language has no display name: Java echoes the code back.
    val known = locale.language.isNotEmpty() && name.isNotBlank() && !name.equals(locale.language, ignoreCase = true)
    return if (known) name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(ui) else it.toString() } else tag
}
