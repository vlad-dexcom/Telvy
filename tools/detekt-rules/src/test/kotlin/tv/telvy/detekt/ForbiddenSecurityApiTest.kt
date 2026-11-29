package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class ForbiddenSecurityApiTest {
    private val rule = ForbiddenSecurityApi()

    private fun findings(code: String) = rule.lint(code)

    private fun assertFindings(expected: Int, code: String) {
        val found = findings(code)
        assertEquals(expected, found.size, found.joinToString("\n") { "${it.location.source}: ${it.message}" })
    }

    @Test
    fun ac30ReportsExplicitImports() {
        listOf(
            "javax.net.ssl.TrustManager",
            "javax.net.ssl.X509TrustManager",
            "javax.net.ssl.X509ExtendedTrustManager",
            "javax.net.ssl.HostnameVerifier",
            "android.webkit.JavascriptInterface",
            "android.webkit.SslErrorHandler",
        ).forEach { assertFindings(1, "import $it\n") }
    }

    @Test
    fun ac30ReportsAliasedImports() {
        assertFindings(1, "import javax.net.ssl.X509TrustManager as Trusty\n")
        assertFindings(1, "import android.webkit.JavascriptInterface as Bridge\n")
    }

    @Test
    fun ac30ReportsStarImportsOfForbiddenPackages() {
        assertFindings(1, "import javax.net.ssl.*\n")
        assertFindings(1, "import android.webkit.*\n")
        assertFindings(0, "import javax.net.*\nimport java.security.*\n")
    }

    @Test
    fun ac31ReportsFullyQualifiedSupertypes() {
        assertFindings(
            1,
            """
            val tm = object : javax.net.ssl.X509TrustManager {
                fun issuers() = Unit
            }
            """.trimIndent(),
        )
    }

    @Test
    fun ac31ReportsFullyQualifiedTypeReferences() {
        assertFindings(1, "fun f(v: javax.net.ssl.HostnameVerifier?) = v\n")
        assertFindings(1, "val list: List<javax.net.ssl.TrustManager> = emptyList()\n")
        assertFindings(1, "fun f(h: android.webkit.SslErrorHandler) = h\n")
    }

    @Test
    fun ac31ReportsFullyQualifiedAnnotations() {
        assertFindings(
            1,
            """
            class Bridge {
                @android.webkit.JavascriptInterface
                fun call(): String = ""
            }
            """.trimIndent(),
        )
    }

    @Test
    fun ac31ReportsClassLiteralsAndQualifiedCalls() {
        assertFindings(1, "val c = javax.net.ssl.X509TrustManager::class\n")
        assertFindings(1, "val v = javax.net.ssl.HostnameVerifier { _, _ -> true }\n")
        assertFindings(1, "val c = javax.net.ssl.X509ExtendedTrustManager::class.java.name\n")
    }

    @Test
    fun ac32ReportsSamLambdaConfigurationCallsWithoutImports() {
        assertFindings(1, "fun f(b: okhttp3.OkHttpClient.Builder) = b.hostnameVerifier { _, _ -> true }\n")
        assertFindings(1, "fun f(b: okhttp3.OkHttpClient.Builder, s: Any, t: Any) = b.sslSocketFactory(s, t)\n")
        assertFindings(
            1,
            "fun f() = javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }\n",
        )
        assertFindings(1, "fun f(s: Any) = javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(s)\n")
        assertFindings(1, "fun f(w: android.webkit.WebView, o: Any) = w.addJavascriptInterface(o, \"app\")\n")
    }

    @Test
    fun ac32ReportsSetterAssignments() {
        assertFindings(
            1,
            """
            fun f(c: javax.net.ssl.HttpsURLConnection) {
                c.hostnameVerifier = javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
            }
            """.trimIndent(),
        )
        assertFindings(1, "fun f(c: javax.net.ssl.HttpsURLConnection, s: Any) { c.sslSocketFactory = s }\n")
        assertFindings(1, "class C { var hostnameVerifier: Any? = null\n fun f(v: Any) { hostnameVerifier = v } }\n")
    }

    @Test
    fun ac32ReportsTrustAndSslErrorOverrides() {
        assertFindings(
            2,
            """
            class Client : android.webkit.WebViewClient() {
                override fun onReceivedSslError(view: Any?, handler: Any?, error: Any?) = Unit
            }
            abstract class Trust {
                abstract fun checkServerTrusted()
            }
            class Bad : Trust() {
                override fun checkServerTrusted() = Unit
            }
            """.trimIndent(),
        )
    }

    @Test
    fun ac33DoesNotReportAllowedApis() {
        assertFindings(
            0,
            """
            import javax.net.ssl.SSLContext
            import javax.net.ssl.TrustManagerFactory
            import javax.net.ssl.HttpsURLConnection
            import android.webkit.WebView
            import android.webkit.WebViewClient

            fun tls(): SSLContext {
                val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                factory.init(null as java.security.KeyStore?)
                val connection = java.net.URL("https://example.com").openConnection() as HttpsURLConnection
                val current = connection.hostnameVerifier
                println(current)
                return SSLContext.getDefault()
            }

            fun web(view: WebView) {
                view.webViewClient = WebViewClient()
                view.settings.javaScriptEnabled = true
                val verifierName = "hostnameVerifier"
                println(verifierName)
            }
            """.trimIndent(),
        )
    }
}
