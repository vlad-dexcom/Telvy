package tv.telvy.core.network

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion

internal actual fun okHttpEngine(): HttpClientEngine = OkHttp.create {
    preconfigured = buildOkHttpClient()
}

/**
 * TLS 1.2/1.3 only (no CLEARTEXT spec), system trust store and default hostname verifier (never overridden),
 * redirects handled by Ktor's HttpRedirect so HttpsOnly can check every hop.
 */
internal fun buildOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectionSpecs(
        listOf(
            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                .build(),
        ),
    )
    .followRedirects(false)
    .followSslRedirects(false)
    .build()
