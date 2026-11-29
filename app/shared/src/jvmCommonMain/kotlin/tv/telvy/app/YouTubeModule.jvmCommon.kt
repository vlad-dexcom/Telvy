package tv.telvy.app

import tv.telvy.data.youtube.innertube.InnerTubeConfig
import tv.telvy.data.youtube.newpipe.NewPipeConfig
import tv.telvy.data.youtube.newpipe.NewPipeYouTubeSourceFactory
import java.util.Locale

internal actual val NewPipeSourceFactory: YouTubeSourceFactory = YouTubeSourceFactory { httpClient, poTokenProvider ->
    NewPipeYouTubeSourceFactory.create(httpClient, newPipeConfig(Locale.getDefault()), poTokenProvider)
}

/**
 * Language tag and country of [locale]. Without a language (`Locale.ROOT` gives "und") the tag falls back to `en-US`;
 * a missing or non-ISO-3166 alpha-2 country falls back to `US`.
 */
internal fun newPipeConfig(locale: Locale): NewPipeConfig = NewPipeConfig(
    languageTag = locale.toLanguageTag().takeIf { locale.language.isNotEmpty() && it != "und" } ?: "en-US",
    country = locale.country.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "US",
)

internal actual fun defaultInnerTubeConfig(): InnerTubeConfig =
    newPipeConfig(Locale.getDefault()).let { InnerTubeConfig(languageTag = it.languageTag, country = it.country) }
