package tv.telvy.core.network

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion

internal actual fun okHttpEngine(): HttpClientEngine = OkHttp.create { configureTelvy() }

/**
 * TLS 1.2/1.3 only (no CLEARTEXT spec), system trust store and default hostname verifier (never overridden).
 * Redirects are handled by Ktor's HttpRedirect so HttpsOnly checks every hop, and OkHttp never replays a request on
 * connection failure (that would bypass the idempotent-only retry policy of HttpRequestRetry).
 */
internal fun OkHttpConfig.configureTelvy() {
    preconfigured = buildOkHttpClient()
    // Ktor's default `config` block re-enables retryOnConnectionFailure; this runs after it.
    config { applyTelvyPolicy() }
}

internal fun buildOkHttpClient(): OkHttpClient = OkHttpClient.Builder().applyTelvyPolicy().build()

private fun OkHttpClient.Builder.applyTelvyPolicy(): OkHttpClient.Builder = apply {
    connectionSpecs(
        listOf(
            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                .build(),
        ),
    )
    followRedirects(false)
    followSslRedirects(false)
    retryOnConnectionFailure(false)
}
