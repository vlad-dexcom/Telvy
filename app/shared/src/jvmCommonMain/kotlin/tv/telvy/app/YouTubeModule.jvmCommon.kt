package tv.telvy.app

import tv.telvy.data.youtube.newpipe.NewPipeConfig
import tv.telvy.data.youtube.newpipe.NewPipeYouTubeSourceFactory
import java.util.Locale

internal actual val NewPipeSourceFactory: YouTubeSourceFactory = YouTubeSourceFactory { httpClient, poTokenProvider ->
    NewPipeYouTubeSourceFactory.create(httpClient, newPipeConfig(Locale.getDefault()), poTokenProvider)
}

/** Language tag and country of [locale]; a missing or non-ISO-3166 alpha-2 country falls back to `US`. */
internal fun newPipeConfig(locale: Locale): NewPipeConfig = NewPipeConfig(
    languageTag = locale.toLanguageTag(),
    country = locale.country.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "US",
)
