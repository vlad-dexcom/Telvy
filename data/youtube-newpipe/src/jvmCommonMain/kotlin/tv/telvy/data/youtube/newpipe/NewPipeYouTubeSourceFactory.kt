package tv.telvy.data.youtube.newpipe

import io.ktor.client.HttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.utils.JavaScript
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.UnavailableReason
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import kotlin.time.Clock

public object NewPipeYouTubeSourceFactory {
    private var created = false

    /** The PoToken provider last installed into NewPipe (NewPipe v0.27.1 has no getter for it). */
    @Volatile
    internal var installedPoTokenBridge: PoTokenBridge? = null
        private set

    /**
     * Installs NewPipe's process-global state (Downloader, localization, PoTokenProvider, Rhino ContextFactory and
     * JavaScriptInterpreter) and returns the source. NewPipe is a global singleton, so a second call throws
     * IllegalStateException. Fails with SecurityException if a foreign Rhino global ContextFactory is installed.
     *
     * [httpClient] must be a dedicated client from core:network createHttpClient WITHOUT any auth plugin (§3.3).
     * [streamUserAgent] is the `User-Agent` of `NewPipeYouTubeSource.streamDeobfuscator`'s stream check: the agent
     * of the client whose stream URLs it checks (signed-in-streams §3.3 step 7).
     */
    @Synchronized
    @Suppress("LongParameterList")
    public fun create(
        httpClient: HttpClient,
        config: NewPipeConfig,
        poTokenProvider: PoTokenProvider = UnavailablePoTokenProvider,
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock = Clock.System,
        streamUserAgent: String = BrowserUserAgent,
    ): NewPipeYouTubeSource {
        check(!created) { "NewPipeYouTubeSourceFactory.create may only be called once per process" }
        val downloader = KtorDownloader(httpClient, config.maxResponseBytes)
        val source = install(
            downloader,
            config,
            poTokenProvider,
            dispatchers,
            clock,
            HttpStreamChecker(downloader.client, streamUserAgent),
            // The extractor's own downloader stops reading at the player JS cap instead of maxResponseBytes.
            KtorDownloader(httpClient, minOf(config.maxResponseBytes, config.maxPlayerJsBytes)),
        )
        created = true
        return source
    }

    /** Installs NewPipe's global state on [downloader]; tests use it to re-initialise with fixtures. */
    @Synchronized
    @Suppress("LongParameterList")
    internal fun install(
        downloader: Downloader,
        config: NewPipeConfig,
        poTokenProvider: PoTokenProvider,
        dispatchers: DispatcherProvider,
        clock: Clock,
        streamChecker: StreamChecker = UnavailableStreamChecker,
        playerJsDownloader: Downloader = downloader,
    ): NewPipeYouTubeSource {
        // Rhino first: no NewPipe state is touched if a foreign global factory is installed (AC-34).
        val rhino = TelvyRhinoContextFactory.installGlobal(config.scriptTimeout)
        JavaScript.setExternalJavaScriptInterpreter(TelvyJavaScriptInterpreter(rhino))
        val tapping = TappingDownloader(downloader)
        NewPipe.init(tapping, localizationOf(config.languageTag), ContentCountry(config.country.uppercase()))
        val bridge = PoTokenBridge(poTokenProvider, config.poTokenTimeout)
        YoutubeStreamExtractor.setPoTokenProvider(bridge)
        installedPoTokenBridge = bridge
        val deobfuscator =
            PlayerJsDeobfuscator(playerJsDownloader, PlayerJsRuntime(rhino), streamChecker, config, dispatchers, clock)
        return NewPipeYouTubeSource(
            DefaultNewPipeGateway(tapping),
            bridge,
            poTokenProvider,
            config,
            dispatchers,
            clock,
            deobfuscator,
        )
    }
}

/** Stream check of sources installed without an HTTP client (fixture tests): always fails, sends nothing. */
private val UnavailableStreamChecker = StreamChecker {
    AppResult.Failure(AppError.Unavailable(UnavailableReason.Unsupported, "streams check unavailable"))
}
