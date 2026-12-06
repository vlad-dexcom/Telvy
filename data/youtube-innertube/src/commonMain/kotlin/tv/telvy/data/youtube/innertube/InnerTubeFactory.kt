package tv.telvy.data.youtube.innertube

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.logging.Logging
import kotlinx.coroutines.CoroutineScope
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.createGoogleApiClient
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public data class InnerTubeConfig(
    /** BCP-47 → context.client.hl. */
    val languageTag: String,
    /** ISO 3166-1 alpha-2 → context.client.gl. */
    val country: String,
    val maxResponseBytes: Long = DefaultMaxResponseBytes,
    /** Minimum interval between watch-time pings while playing. */
    val watchtimeInterval: Duration = 10.seconds,
) {
    init {
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
        require(watchtimeInterval.isPositive()) { "watchtimeInterval must be positive" }
    }
}

private const val DefaultMaxResponseBytes: Long = 8L * 1024 * 1024

public object InnerTubeFactory {
    /**
     * `User-Agent` of the TV `player` identity, sent with its stream URLs (`StreamInfo.requestHeaders`); the app passes
     * it to the NewPipe source's stream check (signed-in-streams §3.3 step 7).
     */
    public const val PLAYER_USER_AGENT: String = TvClient.Player.USER_AGENT

    /**
     * Builds the module's own HttpClient with auth's createGoogleApiClient(engine, networkConfig, tokenProvider,
     * defaultAccountId = { null }). Every request sets AuthAccountKey explicitly, so the default is never used.
     * [engine] = null selects the production OkHttp engine; tests pass a MockEngine.
     * The client is private to the returned instance; it is never exposed or shared.
     *
     * The client's User-Agent is always [TvClient.USER_AGENT] (it replaces [NetworkConfig.userAgent]), and
     * playback-stats pings are never passed to the HTTP logger: their URLs carry `cpn` and tracking parameters.
     *
     * [scope] (the app scope) lets the instance drop the in-memory progress of an account as soon as it is signed out
     * or removed; without it nothing is observed and only [AuthRepository.accounts] gates new entries.
     */
    @Suppress("LongParameterList")
    public fun create(
        engine: HttpClientEngine?,
        networkConfig: NetworkConfig,
        config: InnerTubeConfig,
        authRepository: AuthRepository,
        tokenProvider: AccessTokenProvider,
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock = Clock.System,
        scope: CoroutineScope? = null,
    ): InnerTubeAuthenticatedYouTube {
        val client = createGoogleApiClient(
            engine = engine,
            config = networkConfig.copy(userAgent = TvClient.USER_AGENT),
            tokenProvider = tokenProvider,
            defaultAccountId = { null },
        ).config {
            // Adds a filter to the Logging plugin installed by core:network (plugin configurations are merged).
            // Pings are skipped by marker and, defensively, by path (tracking URLs may use either allowed host).
            install(Logging) {
                filter { request ->
                    val path = request.url.encodedPathSegments.joinToString("/")
                    !request.attributes.contains(StatsPing) && "api/stats" !in path
                }
            }
        }
        val http = InnerTubeHttp(client, config.maxResponseBytes)
        return InnerTubeAuthenticatedYouTube(
            http = http,
            accounts = AccountCalls(authRepository, tokenProvider),
            dispatchers = dispatchers,
            clock = clock,
            initialConfig = config,
            scope = scope,
        )
    }
}
