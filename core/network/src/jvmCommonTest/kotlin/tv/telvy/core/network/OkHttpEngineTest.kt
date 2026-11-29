package tv.telvy.core.network

import io.ktor.client.engine.okhttp.OkHttpConfig
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OkHttpEngineTest {
    // The engine's effective client: `preconfigured` plus Ktor's default `config` block plus ours.
    private val client = OkHttpConfig().apply { configureTelvy() }.effectiveClient()
    private val defaults = OkHttpClient()

    @Test
    fun ac8NoCleartextAndOnlyTls12Or13() {
        assertFalse(client.connectionSpecs.any { it == ConnectionSpec.CLEARTEXT || !it.isTls })
        client.connectionSpecs.forEach { spec ->
            assertEquals(setOf(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2), spec.tlsVersions?.toSet())
        }
        assertTrue(client.connectionSpecs.isNotEmpty())
    }

    @Test
    fun ac8UsesDefaultHostnameVerifierAndSystemTrust() {
        assertSame(defaults.hostnameVerifier, client.hostnameVerifier)
        assertEquals(defaults.x509TrustManager?.javaClass, client.x509TrustManager?.javaClass)
        assertEquals(defaults.sslSocketFactory.javaClass, client.sslSocketFactory.javaClass)
        assertEquals(defaults.certificatePinner, client.certificatePinner)
    }

    @Test
    fun ac8OkHttpDoesNotFollowRedirectsItself() {
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }

    @Test
    fun ac10OkHttpNeverReplaysRequestsOnConnectionFailure() {
        // Ktor's default engine config turns this on; it would silently re-send POSTs.
        assertTrue(OkHttpConfig().effectiveClient().retryOnConnectionFailure, "precondition: Ktor default")
        assertFalse(client.retryOnConnectionFailure)
        assertFalse(buildOkHttpClient().retryOnConnectionFailure)
    }

    @Test
    fun ac8ProductionFactoryBuildsAnOkHttpClient() {
        createHttpClient(NetworkConfig(userAgent = "Telvy/test")).use { client ->
            assertEquals("OkHttpEngine", client.engine::class.simpleName)
        }
    }
}

/**
 * The client the Ktor OkHttp engine derives from this config, built the way `OkHttpEngine` does it
 * (`preconfigured.newBuilder().apply(config)`). `config` is internal in Ktor, hence reflection.
 */
@Suppress("UNCHECKED_CAST")
private fun OkHttpConfig.effectiveClient(): OkHttpClient {
    val getter = OkHttpConfig::class.java.methods.single { it.name.startsWith("getConfig") && it.parameterCount == 0 }
    val config = getter.invoke(this) as OkHttpClient.Builder.() -> Unit
    return (preconfigured ?: OkHttpClient()).newBuilder().apply(config).build()
}

/** core-modules AC-40 = player-media3 AC-9: the media client shares the core TLS policy and adds nothing. */
class MediaOkHttpClientTest {
    private val media = createMediaOkHttpClient()
    private val core = buildOkHttpClient()
    private val defaults = OkHttpClient()

    @Test
    fun ac40Ac9SameConnectionSpecsAsTheCoreClient() {
        assertEquals(core.connectionSpecs, media.connectionSpecs)
        assertFalse(media.connectionSpecs.any { it == ConnectionSpec.CLEARTEXT || !it.isTls })
        media.connectionSpecs.forEach {
            assertEquals(setOf(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2), it.tlsVersions?.toSet())
        }
    }

    @Test
    fun ac40Ac9PlatformDefaultTrustAndHostnameVerifier() {
        assertSame(core.hostnameVerifier, media.hostnameVerifier)
        assertSame(defaults.hostnameVerifier, media.hostnameVerifier)
        assertEquals(core.sslSocketFactory.javaClass, media.sslSocketFactory.javaClass)
        assertEquals(defaults.x509TrustManager?.javaClass, media.x509TrustManager?.javaClass)
        assertEquals(defaults.certificatePinner, media.certificatePinner)
    }

    @Test
    fun ac40Ac9NoRedirectsAndNoRetries() {
        assertFalse(media.followRedirects)
        assertFalse(media.followSslRedirects)
        assertFalse(media.retryOnConnectionFailure)
    }

    @Test
    fun ac40Ac9NoInterceptorsCredentialsCookiesOrCache() {
        assertTrue(media.interceptors.isEmpty())
        assertTrue(media.networkInterceptors.isEmpty())
        assertSame(Authenticator.NONE, media.authenticator)
        assertSame(Authenticator.NONE, media.proxyAuthenticator)
        assertSame(CookieJar.NO_COOKIES, media.cookieJar)
        assertNull(media.cache)
    }
}
