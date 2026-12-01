package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.withContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.feature.channel.ChannelViewModel
import tv.telvy.feature.auth.AccountSwitcherViewModel
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.PlayerViewModel
import tv.telvy.feature.player.SegmentSkipSource
import tv.telvy.feature.playlist.PlaylistViewModel
import tv.telvy.feature.search.DatabaseSearchHistoryRepository
import tv.telvy.feature.search.SearchHistoryRepository
import tv.telvy.feature.search.SearchRequests
import tv.telvy.feature.search.SearchViewModel
import tv.telvy.feature.video.VideoViewModel

/** Dedicated plain `core:network` client for images (no auth plugin, no cookies); never the GoogleApiHttpClient. */
public val ImageHttpClient: Qualifier = named("images")

/**
 * features-public bindings (§3.10): the image client (the Coil `ImageLoader` itself is bound in [platformModule]:
 * platform context and cache directory), the feature ViewModels and the segment hook (SponsorBlock, third-party
 * §3.6.1; its services come from [thirdPartyModule]). `YouTubeSource` comes from [youtubeModule], the `PlayerEngine`
 * from [playerEngineModule] (through the [PlayerEngineLoader]).
 */
public val featuresModule: Module = module {
    single<HttpClient>(ImageHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<SearchHistoryRepository> { DatabaseSearchHistoryRepository(get(), get(), get()) }
    // home-personalized §3.6: Koin start and the first composition create no auth repository or InnerTube client;
    // Home's first coroutine resolves them on the IO dispatcher (the AuthenticatedYouTube only for a signed-in user).
    viewModel {
        val koin = getKoin()
        val io = get<DispatcherProvider>().io
        HomeViewModel(
            source = get(),
            auth = { withContext(io) { koin.get<AuthRepository>() } },
            youtube = { withContext(io) { koin.get<AuthenticatedYouTube>() } },
            continueWatching = { withContext(io) { koin.get<ContinueWatchingSource>() } },
        )
    }
    // account-switcher §3.2: one per window (TelvyApp's root); the repository is resolved on io on its first use.
    viewModel {
        val koin = getKoin()
        AccountSwitcherViewModel(auth = { koin.get<AuthRepository>() }, dispatchers = get())
    }
    // voice-search §3.8: the app-scoped request hand-off; VoiceInput comes from platformModule.
    single { SearchRequests() }
    viewModel { SearchViewModel(get(), get(), get(), get(), get()) }
    // voice-search §3.8: in-memory hand-off from ExternalSearchActivity; nothing is created or read at Koin start.
    single { ExternalNavigation() }
    single<SegmentSkipSource> { SponsorBlockSegmentSkipSource(get(), get(), get(), get(AppScope)) }
    viewModel { (id: VideoId) -> VideoViewModel(id, get(), get()) }
    // library §3.8 (PR-L2): PlayerDestination waits for the loader, so this reads its result and never creates the
    // history on the main thread; a failed creation stays PlaybackHistory.None instead of being retried here.
    viewModel { (args: PlayerArgs) ->
        val history = get<PlaybackHistoryLoader>().start().value ?: PlaybackHistory.None
        // remote-control §3.7/§3.9: the hub exists on receivers only; elsewhere the player gets null.
        PlayerViewModel(args, get(), get(), get(), get(), get(), history, getOrNull<RemotePlaybackHub>())
    }
    viewModel { (id: ChannelId) -> ChannelViewModel(id, get()) }
    viewModel { (id: PlaylistId) -> PlaylistViewModel(id, get()) }
    // Synchronous by default; the Desktop app overrides it to create the engine (libmpv) in the background.
    single {
        val koin = getKoin()
        PlayerEngineLoader { koin.get<PlayerEngine>() }
    }
}
