package tv.telvy.tools.release

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import tv.telvy.data.updater.UpdateTrust
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** packaging AC-12: verify-public downloads anonymously and compares the published release with dist/. */
class VerifyPublicTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded.takeLast(32).toByteArray())
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val served = mutableMapOf<String, ByteArray>()

    /** Paths that answer with [staleBody] for their first requests (the lagging `releases/latest` redirect). */
    private val stale = Collections.synchronizedMap(mutableMapOf<String, Int>())
    private val staleBody = "{}".toByteArray()
    private val authorizationHeaders = Collections.synchronizedList(mutableListOf<String?>())

    init {
        server.createContext("/") { exchange ->
            authorizationHeaders += exchange.requestHeaders.getFirst("Authorization")
            val path = exchange.requestURI.path
            val staleLeft = stale[path] ?: 0
            if (staleLeft > 0) stale[path] = staleLeft - 1
            val body = if (staleLeft > 0) staleBody else served[path]
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { exchange.responseBody.write(it) }
            exchange.close()
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private val base get() = "http://127.0.0.1:${server.address.port}"

    private fun sign(bytes: ByteArray): ByteArray {
        val signature = Signature.getInstance("Ed25519").apply {
            initSign(keyPair.private)
            update(UpdateTrust.DOMAIN.encodeToByteArray() + bytes)
        }.sign()
        return (Base64.getEncoder().encodeToString(signature) + "\n").toByteArray()
    }

    private fun manifest(apk: ByteArray, dmg: ByteArray): ByteArray {
        val prefix = "https://github.com/vlad-dexcom/Telvy/releases/download/v0.1.0/"
        return """{"schema":1,"version":"0.1.0","releasedAt":"2026-12-01T00:00:00Z","notes":{"en":"First release."},
            |"artifacts":[{"platform":"ANDROID","kind":"apk","arch":"universal","url":"${prefix}telvy-0.1.0.apk",
            |"size":${apk.size},"sha256":"${sha256(apk)}","packageName":"tv.telvy","versionCode":100,
            |"signingCertSha256":["${"a".repeat(64)}"]},{"platform":"MACOS","kind":"dmg","arch":"arm64",
            |"url":"${prefix}Telvy-0.1.0-arm64.dmg","size":${dmg.size},"sha256":"${sha256(dmg)}"}]}
        """.trimMargin().replace("\n", "").toByteArray()
    }

    /** dist/ and the same files served under both release paths. */
    private fun publish(): File {
        val dist = temp.newFolder("dist")
        val apk = "apk-bytes".toByteArray()
        val dmg = "dmg-bytes".toByteArray()
        val files = linkedMapOf(
            "telvy-0.1.0.apk" to apk,
            "Telvy-0.1.0-arm64.dmg" to dmg,
            "telvy-0.1.0-mapping.txt" to "mapping".toByteArray(),
        )
        files.forEach { (name, bytes) -> File(dist, name).writeBytes(bytes) }
        File(dist, "SHA256SUMS").writeText(Checksums.render(dist.toPath()))
        val json = manifest(apk, dmg)
        File(dist, "telvy-update.json").writeBytes(json)
        File(dist, "telvy-update.json.sig").writeBytes(sign(json))
        dist.listFiles()!!.forEach { file ->
            served["/releases/download/v0.1.0/${file.name}"] = file.readBytes()
            served["/releases/latest/download/${file.name}"] = file.readBytes()
        }
        return dist
    }

    private fun verify(keys: List<String> = listOf(publicKey)): ToolHarness {
        val harness = ToolHarness(temp.root.toPath(), keys, base)
        harness.run("verify-public", "--version", "0.1.0", "--dist", "dist").let { code ->
            harness.stdout.let { if (code == 0) assertContains(it, "verify-public OK") }
        }
        return harness
    }

    private fun assertFails(reason: String, keys: List<String> = listOf(publicKey)) {
        val harness = ToolHarness(temp.root.toPath(), keys, base)
        assertEquals(1, harness.run("verify-public", "--version", "0.1.0", "--dist", "dist"), harness.stdout)
        assertContains(harness.stderr, reason)
    }

    @Test
    fun packagingAc12PassesAnonymouslyOnAMatchingRelease() {
        publish()
        val harness = verify()
        assertContains(harness.stdout, "OK: $base/releases/latest/download/telvy-update.json")
        assertContains(harness.stdout, "OK: $base/releases/download/v0.1.0/Telvy-0.1.0-arm64.dmg")
        // GH_TOKEN/GITHUB_TOKEN in the environment would change nothing: no request carries credentials.
        assertTrue(authorizationHeaders.isNotEmpty())
        assertTrue(authorizationHeaders.all { it == null }, authorizationHeaders.toString())
        val source = File("src/main/kotlin/tv/telvy/tools/release/VerifyPublic.kt").readText()
        assertTrue("getenv" !in source && "Authorization\"" !in source)
    }

    @Test
    fun packagingAc12FailsOnDifferentManifestOrSignature() {
        val dist = publish()
        served["/releases/latest/download/telvy-update.json"] = "{}".toByteArray()
        assertFails("published telvy-update.json at $base/releases/latest/download/telvy-update.json differs")
        served["/releases/latest/download/telvy-update.json"] = File(dist, "telvy-update.json").readBytes()
        served["/releases/download/v0.1.0/telvy-update.json.sig"] = sign("other".toByteArray())
        assertFails("published telvy-update.json.sig")
    }

    @Test
    fun packagingAc12FailsOnArtifactHashOrMissingAsset() {
        publish()
        served["/releases/download/v0.1.0/telvy-0.1.0-mapping.txt"] = "tampered".toByteArray()
        assertFails("published telvy-0.1.0-mapping.txt does not match SHA256SUMS")
        served.remove("/releases/download/v0.1.0/telvy-0.1.0-mapping.txt")
        assertFails("HTTP 404")
    }

    @Test
    fun packagingAc12FailsWhenTheEmbeddedKeysRejectTheSignature() {
        publish()
        val otherKey = Base64.getEncoder().encodeToString(
            KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded.takeLast(32).toByteArray(),
        )
        assertFails("manifest rejected with the embedded keys", keys = listOf(otherKey))
    }

    @Test
    fun releaseCiVerifyPublicRetriesWhileLatestLags() {
        publish()
        stale["/releases/latest/download/telvy-update.json"] = 3
        val harness = ToolHarness(temp.root.toPath(), listOf(publicKey), base, java.time.Duration.ofSeconds(10))
        assertEquals(0, harness.run("verify-public", "--version", "0.1.0", "--dist", "dist"), harness.stderr)
        assertEquals(3, harness.stdout.lines().count { it.startsWith("not yet: published telvy-update.json") })
        assertContains(harness.stdout, "verify-public OK")

        stale["/releases/latest/download/telvy-update.json"] = 1000
        val shortWindow = ToolHarness(temp.root.toPath(), listOf(publicKey), base, java.time.Duration.ofMillis(200))
        assertEquals(1, shortWindow.run("verify-public", "--version", "0.1.0", "--dist", "dist"))
        assertContains(shortWindow.stderr, "differs from dist/telvy-update.json")
    }
}
