package tv.telvy.player.api

private val HTTPS_URL = Regex("^https://([^/?#:@\\s]+)(:[0-9]{1,5})?([/?#]\\S*)?$", RegexOption.IGNORE_CASE)
private val ANY_URL = Regex("[A-Za-z][A-Za-z0-9+.-]*://\\S*")

internal const val UrlMask: String = "[URL]"

/** Lower-cased host of an absolute `https://` URL without user info, or null for anything else. */
internal fun httpsHostOf(url: String): String? = HTTPS_URL.matchEntire(url)?.groupValues?.get(1)?.lowercase()

internal fun maskUrls(text: String): String = ANY_URL.replace(text, UrlMask)
