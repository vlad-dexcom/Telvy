package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.test.lint
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/** remote-control AC-41. */
class LanSocketApiTest {
    private val rule = LanSocketApi()

    private fun assertFindings(expected: Int, code: String) {
        val found = rule.lint(code)
        assertEquals(expected, found.size, found.joinToString("\n") { "${it.location.source}: ${it.message}" })
    }

    /** Lints [code] as `data/remote/src/jvmCommonMain/kotlin/tv/telvy/data/remote/LanSockets.kt`. */
    private fun lanSocketsFindings(code: String): Int = findingsAt(
        "jvmCommonMain/kotlin/tv/telvy/data/remote/LanSockets.kt",
        code
    )

    /** Lints [code] as `data/remote/src/<path>`. */
    private fun findingsAt(path: String, code: String): Int {
        val root = Files.createTempDirectory("lan-sockets")
        val file = root.resolve("data/remote/src/$path")
        file.parent.createDirectories()
        file.writeText(code)
        return rule.lint(file).size
    }

    @Test
    fun ac41ReportsSocketTypesOutsideLanSockets() {
        listOf("ServerSocket", "DatagramSocket", "MulticastSocket").forEach { type ->
            assertFindings(1, "import java.net.$type\n")
            assertFindings(1, "fun f(s: java.net.$type) = s\n")
            assertFindings(1, "val c = $type::class\n")
        }
        listOf("ServerSocketChannel", "DatagramChannel").forEach { type ->
            assertFindings(1, "import java.nio.channels.$type\n")
            assertFindings(1, "val c = java.nio.channels.$type.open()\n")
        }
        assertFindings(1, "import java.net.ServerSocket as Server\n")
        assertFindings(1, "import java.net.*\n")
        assertFindings(1, "import java.nio.channels.*\n")
        assertFindings(0, "import java.net.Socket\nimport java.net.InetAddress\nval s = java.net.Socket()\n")
    }

    @Test
    fun ac41AllowsExplicitAddressFormsInLanSockets() {
        val code = """
            import java.net.DatagramSocket
            import java.net.InetSocketAddress
            import java.net.MulticastSocket
            import java.net.ServerSocket

            fun open(lan: java.net.InetAddress, group: java.net.InetAddress) {
                ServerSocket(0, 8, lan)
                MulticastSocket(InetSocketAddress(group, 1900))
                DatagramSocket(InetSocketAddress(lan, 0))
            }
        """.trimIndent()
        assertEquals(0, lanSocketsFindings(code))
        // The same file anywhere else: 3 socket imports + 3 socket constructor calls.
        assertFindings(6, code)
    }

    @Test
    fun ac41ReportsWildcardFormsEverywhereIncludingLanSockets() {
        val wildcard = listOf(
            "ServerSocket()",
            "ServerSocket(1900)",
            "ServerSocket(1900, 8)",
            "DatagramSocket()",
            "DatagramSocket(1900)",
            "MulticastSocket()",
            "MulticastSocket(1900)",
            "MulticastSocket(port)",
            "DatagramSocket(address)",
        )
        wildcard.forEach { call ->
            assertEquals(1, lanSocketsFindings("fun f(port: Int, address: Any) { $call }\n"), call)
        }
        assertEquals(1, lanSocketsFindings("val a = java.net.InetSocketAddress(1900)\n"))
        assertEquals(1, lanSocketsFindings("fun f(s: java.io.Closeable) { s.bind(null) }\n"))
        assertEquals(1, lanSocketsFindings("val a = InetAddress.anyLocalAddress\n"))
        assertEquals(1, lanSocketsFindings("val a = \"0.0.0.0\"\n"))
        assertEquals(1, lanSocketsFindings("val a = \"::\"\n"))
        val allowed = "val a = \"::1\"\nval b = \"0.0.0.1\"\nval c = java.net.InetSocketAddress(\"x\", 1)\n"
        assertEquals(0, lanSocketsFindings(allowed))
        assertEquals(0, lanSocketsFindings("fun f(s: java.io.Closeable, a: Any) { s.bind(a) }\n"))
    }

    @Test
    fun ac41WildcardFormsOutsideLanSocketsAreReportedTwice() {
        // Once for the socket type outside LanSockets.kt, once for the wildcard form.
        assertFindings(2, "val s = java.net.ServerSocket(8080)\n")
        assertFindings(1, "val a = java.net.InetSocketAddress(8080)\n")
    }

    /** remote-sender AC-S9: client sockets in data/remote main code only through LanSockets (bound to the LAN). */
    @Test
    fun senderAcS9ReportsSocketConstructionInRemoteMainSources() {
        val code = "fun f(a: java.net.InetAddress) {\n    java.net.Socket()\n    java.net.Socket(a, 80)\n}\n"
        assertEquals(2, findingsAt("jvmCommonMain/kotlin/tv/telvy/data/remote/sender/DialHttpClient.kt", code))
        assertEquals(2, findingsAt("androidMain/kotlin/tv/telvy/data/remote/X.kt", code))
        assertEquals(0, lanSocketsFindings(code))
        // Test helpers (raw HTTP clients against the receiver) and other modules are not covered.
        assertEquals(0, findingsAt("desktopTest/kotlin/tv/telvy/data/remote/LanTestSupport.kt", code))
        assertFindings(0, code)
    }
}
