// The host constant names are fixed by the third-party spec §3.2.
@file:Suppress("TopLevelPropertyNaming")

package tv.telvy.data.dearrow

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestRetry
import tv.telvy.core.network.HttpLogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import kotlin.time.Duration.Companion.seconds

// Same server as SponsorBlock, separate client (spec §7 decision 6).
internal const val DEARROW_HOST = "sponsor.ajay.app"

internal const val DEARROW_THUMB_HOST = "dearrow-thumb.ajay.app"

/**
 * The DeArrow branding client (spec §3.2, §3.8): `core:network` [createHttpClient] (HTTPS-only, retry policy, no
 * `GoogleAuth`, no cookie storage) with a 10 s request timeout, 5xx retries that ignore `Retry-After`, HTTP logging
 * forced off (spec §3.2 rule 6) and pinned to `sponsor.ajay.app`. Thumbnails are not fetched with it (spec §3.5.2).
 * [engine] is for tests; null = OkHttp.
 */
public fun createDeArrowHttpClient(config: NetworkConfig, engine: HttpClientEngine? = null): HttpClient {
    val serviceConfig = config.copy(requestTimeout = 10.seconds, logLevel = HttpLogLevel.None)
    val block: HttpClientConfig<*>.() -> Unit = {
        install(ThirdPartyHostPin) { host = DEARROW_HOST }
        // Adds to core's retry configuration: a 5xx `Retry-After` (e.g. 86400) must not stall a call for hours.
        install(HttpRequestRetry) { exponentialDelay(respectRetryAfterHeader = false) }
    }
    return if (engine == null) {
        createHttpClient(serviceConfig, block)
    } else {
        createHttpClient(engine, serviceConfig, block)
    }
}
