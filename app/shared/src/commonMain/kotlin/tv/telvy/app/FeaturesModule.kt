package tv.telvy.app

import io.ktor.client.HttpClient
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.search.DatabaseSearchHistoryRepository
import tv.telvy.feature.search.SearchHistoryRepository
import tv.telvy.feature.search.SearchViewModel

/** Dedicated plain `core:network` client for images (no auth plugin, no cookies); never the GoogleApiHttpClient. */
public val ImageHttpClient: Qualifier = named("images")

/**
 * features-public bindings (§3.10): the image client (the Coil `ImageLoader` itself is bound in [platformModule]:
 * platform context and cache directory) and the feature ViewModels. `YouTubeSource` comes from [youtubeModule].
 */
public val featuresModule: Module = module {
    single<HttpClient>(ImageHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
    single<SearchHistoryRepository> { DatabaseSearchHistoryRepository(get(), get(), get()) }
    viewModel { HomeViewModel(get()) }
    viewModel { SearchViewModel(get(), get(), get()) }
}
