package tv.telvy.app

import io.ktor.client.HttpClient
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.innertube.InnerTubeConfig
import tv.telvy.data.youtube.innertube.InnerTubeFactory
import tv.telvy.data.youtube.newpipe.NewPipeConfig
import tv.telvy.data.youtube.newpipe.NewPipeYouTubeSource
import tv.telvy.data.youtube.newpipe.NewPipeYouTubeSourceFactory
import java.util.Locale

internal actual fun newPipeSourceFactory(locale: ContentLocale): YouTubeSourceFactory = NewPipeSourceFactory(locale)

/** The production factory; [config] is the NewPipe localization it passes on. */
internal class NewPipeSourceFactory(locale: ContentLocale) : YouTubeSourceFactory {
    val config: NewPipeConfig = newPipeConfig(locale)

    override fun create(httpClient: HttpClient, poTokenProvider: PoTokenProvider): YouTubeSource =
        NewPipeYouTubeSourceFactory.create(
            httpClient,
            config,
            poTokenProvider,
            streamUserAgent = InnerTubeFactory.PLAYER_USER_AGENT,
        )

    override fun deobfuscator(source: YouTubeSource): StreamDeobfuscator =
        (source as? NewPipeYouTubeSource)?.streamDeobfuscator ?: UnavailableStreamDeobfuscator
}

/** [newPipeConfig] of the [ContentLocale] language and country. */
internal fun newPipeConfig(locale: ContentLocale): NewPipeConfig {
    val region = locale.country.takeIf(::isRegion).orEmpty()
    return newPipeConfig(Locale.Builder().setLanguage(locale.language).setRegion(region).build())
}

private fun isRegion(country: String): Boolean = country.length == 2 && country.all(Char::isLetter)

/**
 * Language tag and country of [locale]. Without a language (`Locale.ROOT` gives "und") the tag falls back to `en-US`;
 * a missing or non-ISO-3166 alpha-2 country falls back to `US`.
 */
internal fun newPipeConfig(locale: Locale): NewPipeConfig = NewPipeConfig(
    languageTag = locale.toLanguageTag().takeIf { locale.language.isNotEmpty() && it != "und" } ?: "en-US",
    country = locale.country.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "US",
)

internal actual fun innerTubeConfig(locale: ContentLocale): InnerTubeConfig =
    newPipeConfig(locale).let { InnerTubeConfig(languageTag = it.languageTag, country = it.country) }
