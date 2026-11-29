package tv.telvy.app

import io.ktor.client.HttpClient
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient

/** Dedicated plain `core:network` client for images (no auth plugin, no cookies); never the GoogleApiHttpClient. */
public val ImageHttpClient: Qualifier = named("images")

/**
 * features-public bindings (§3.10). PR-A: the image client; the Coil `ImageLoader` itself is bound in
 * [platformModule] (platform context and cache directory). Feature ViewModels are added by later PRs.
 */
public val featuresModule: Module = module {
    single<HttpClient>(ImageHttpClient) { createHttpClient(get<NetworkConfig>()) } onClose { it?.close() }
}
