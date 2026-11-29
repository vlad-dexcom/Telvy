package tv.telvy.app

import io.ktor.client.HttpClient
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import tv.telvy.data.youtube.api.YouTubeSource

/** Dedicated plain `core:network` client for NewPipe (no auth plugin, no cookies); never the GoogleApiHttpClient. */
public val YouTubeHttpClient: Qualifier = named("youtube")

/** Creates the process-wide [YouTubeSource] (NewPipe allows one per process); a seam for the wiring test. */
internal fun interface YouTubeSourceFactory {
    fun create(httpClient: HttpClient, poTokenProvider: PoTokenProvider): YouTubeSource
}

/**
 * The single [YouTubeSource] binding of the app (features-public §6.2), shared by every feature screen: NewPipe on
 * [YouTubeHttpClient], locale and country from the app locale (fallback `en-US`), and [UnavailablePoTokenProvider]
 * (no `potoken` task, §2). The bound [LazyYouTubeSource] creates the client and NewPipe on the first request, on
 * `DispatcherProvider.io`, so Koin start and the first composition stay free of I/O (app-shells AC-11).
 */
public val youtubeModule: Module = module {
    single<HttpClient>(YouTubeHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<PoTokenProvider> { UnavailablePoTokenProvider }
    single<YouTubeSourceFactory> { NewPipeSourceFactory }
    single<YouTubeSource> {
        val koin = getKoin()
        LazyYouTubeSource(get<DispatcherProvider>().io) {
            koin.get<YouTubeSourceFactory>().create(koin.get(YouTubeHttpClient), koin.get())
        }
    }
}

/** `NewPipeYouTubeSourceFactory.create` with a `NewPipeConfig` from the system locale (JVM-only module). */
internal expect val NewPipeSourceFactory: YouTubeSourceFactory
