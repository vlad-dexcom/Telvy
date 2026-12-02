package tv.telvy.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.auth.DefaultAuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContinueWatchingSource
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.innertube.InnerTubeConfig
import tv.telvy.data.youtube.innertube.InnerTubeFactory
import tv.telvy.feature.library.DatabaseLocalWatchHistory
import tv.telvy.feature.library.DefaultContinueWatching
import tv.telvy.feature.library.DefaultPlaybackHistory
import tv.telvy.feature.library.HistoryChanges
import tv.telvy.feature.library.LibraryViewModel
import tv.telvy.feature.library.LocalWatchHistory

/**
 * library bindings (library §3.8). The single [AuthenticatedYouTube] is the InnerTube instance created with the one
 * [DefaultAuthRepository] as both repository and token provider; it owns its `GoogleAuth` client, which is never
 * bound. Everything is lazy: Koin start and Home create none of it (app-shells AC-11).
 */
public val libraryModule: Module = module {
    single<AuthenticatedYouTube> {
        val auth = get<DefaultAuthRepository>()
        val config = innerTubeConfig(get<ContentLocale>())
        InnerTubeFactory.create(
            engine = null,
            networkConfig = get<NetworkConfig>(),
            config = config,
            authRepository = auth,
            tokenProvider = auth,
            dispatchers = get(),
            clock = get(),
            scope = get<CoroutineScope>(AppScope),
        )
    }
    single<LocalWatchHistory> { DatabaseLocalWatchHistory(get(), get(), get()) }
    single<PlaybackHistory>(createdAtStart = false) {
        DefaultPlaybackHistory(
            youtube = get(),
            auth = get(),
            local = get(),
            settings = get(),
            clock = get(),
            scope = get<CoroutineScope>(AppScope),
            changes = get(),
        )
    }
    // continue-watching §3.9: one HistoryChanges shared by the recorder and the row; created lazily, off the main
    // thread, when Home resolves the source after the account state has loaded.
    single { HistoryChanges() }
    single<ContinueWatchingSource> {
        val io = get<DispatcherProvider>().io
        val koin = getKoin()
        DefaultContinueWatching(
            youtube = { withContext(io) { koin.get<AuthenticatedYouTube>() } },
            auth = get(),
            local = get(),
            changes = get(),
            clock = get(),
            scope = get<CoroutineScope>(AppScope),
        )
    }
    single { PlaybackHistoryLoader(get<DispatcherProvider>().io) { getKoin().get<PlaybackHistory>() } }
    viewModel { LibraryViewModel(get(), get(), get(), source = get()) }
}

/**
 * hl/gl from the bound [ContentLocale] (settings-feature §3.7), with the same rule and fallbacks (`en-US`, `US`) as
 * the NewPipe source.
 */
internal expect fun innerTubeConfig(locale: ContentLocale): InnerTubeConfig
