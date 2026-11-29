package tv.telvy.core.network

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OkHttpEngineTest {
    private val client = buildOkHttpClient()
    private val defaults = OkHttpClient()

    @Test
    fun ac8_noCleartextAndOnlyTls12Or13() {
        assertFalse(client.connectionSpecs.any { it == ConnectionSpec.CLEARTEXT || !it.isTls })
        client.connectionSpecs.forEach { spec ->
            assertEquals(setOf(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2), spec.tlsVersions?.toSet())
        }
        assertTrue(client.connectionSpecs.isNotEmpty())
    }

    @Test
    fun ac8_usesDefaultHostnameVerifierAndSystemTrust() {
        assertSame(defaults.hostnameVerifier, client.hostnameVerifier)
        assertEquals(defaults.x509TrustManager?.javaClass, client.x509TrustManager?.javaClass)
        assertEquals(defaults.sslSocketFactory.javaClass, client.sslSocketFactory.javaClass)
        assertEquals(defaults.certificatePinner, client.certificatePinner)
    }

    @Test
    fun ac8_okHttpDoesNotFollowRedirectsItself() {
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }

    @Test
    fun ac8_productionFactoryBuildsAnOkHttpClient() {
        createHttpClient(NetworkConfig(userAgent = "Telvy/test")).use { client ->
            assertEquals("OkHttpEngine", client.engine::class.simpleName)
        }
    }
}
