package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.DeobfuscatingPlayer
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import tv.telvy.data.youtube.api.YouTubeSource

/** Dedicated plain `core:network` client for NewPipe (no auth plugin, no cookies); never the GoogleApiHttpClient. */
public val YouTubeHttpClient: Qualifier = named("youtube")

/** Creates the process-wide [YouTubeSource] (NewPipe allows one per process); a seam for the wiring test. */
internal fun interface YouTubeSourceFactory {
    fun create(httpClient: HttpClient, poTokenProvider: PoTokenProvider): YouTubeSource

    /** The n/sig extractor of a [create]d source (signed-in-streams §3.6); without one age-gated videos fail. */
    fun deobfuscator(source: YouTubeSource): StreamDeobfuscator = UnavailableStreamDeobfuscator
}

/** For sources without an extractor: every call fails, nothing is sent. */
internal object UnavailableStreamDeobfuscator : StreamDeobfuscator {
    private val unavailable = AppResult.Failure(
        AppError.Unavailable(UnavailableReason.Unsupported, "no stream deobfuscator"),
    )

    override suspend fun player(): AppResult<DeobfuscatingPlayer> = unavailable

    override suspend fun verify(url: String): AppResult<Unit> = unavailable
}

/**
 * The single [YouTubeSource] binding of the app (features-public §6.2), shared by every feature screen: NewPipe on
 * [YouTubeHttpClient], language and country from the bound [ContentLocale] (fallback `en-US`), and
 * [UnavailablePoTokenProvider]
 * (no `potoken` task, §2). The bound [LazyYouTubeSource] creates the client and NewPipe on the first request, on
 * `DispatcherProvider.io`, so Koin start and the first composition stay free of I/O (app-shells AC-11). It is wrapped
 * by [SignedInFallbackYouTubeSource] (signed-in-streams §3.6), which resolves the auth repository, the
 * [AuthenticatedYouTube] and the source's extractor only for an age-restricted video, also on `io`.
 */
public val youtubeModule: Module = module {
    single<HttpClient>(YouTubeHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<PoTokenProvider> { UnavailablePoTokenProvider }
    single<YouTubeSourceFactory> { newPipeSourceFactory(get<ContentLocale>()) }
    single<YouTubeSource> {
        val koin = getKoin()
        val io = get<DispatcherProvider>().io
        val anonymous = LazyYouTubeSource(io) {
            koin.get<YouTubeSourceFactory>().create(koin.get(YouTubeHttpClient), koin.get())
        }
        SignedInFallbackYouTubeSource(
            anonymous = anonymous,
            authenticated = { withContext(io) { koin.get<AuthenticatedYouTube>() } },
            deobfuscator = { koin.get<YouTubeSourceFactory>().deobfuscator(anonymous.created()) },
            auth = { withContext(io) { koin.get<AuthRepository>() } },
            clock = get(),
            scope = get<CoroutineScope>(AppScope),
        )
    }
}

/**
 * `NewPipeYouTubeSourceFactory.create` with a `NewPipeConfig` from the explicit [ContentLocale] (JVM-only module):
 * the effective app language and the original system country (settings-feature §3.7).
 */
internal expect fun newPipeSourceFactory(locale: ContentLocale): YouTubeSourceFactory
