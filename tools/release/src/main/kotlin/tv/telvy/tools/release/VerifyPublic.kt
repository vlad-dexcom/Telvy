package tv.telvy.tools.release

import tv.telvy.core.common.AppResult
import tv.telvy.data.updater.ManifestVerifier
import tv.telvy.data.updater.UpdateEndpoints
import tv.telvy.data.updater.UpdateManifest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import kotlin.io.encoding.Base64

/**
 * packaging AC-12/AC-14: downloads the published release exactly as an app or a user would — anonymously (no
 * `Authorization` header; `GH_TOKEN`/`GITHUB_TOKEN` are never read) — and checks it against `dist/`: manifest and
 * signature bytes from both `releases/latest/download/` and `releases/download/v<x.y.z>/`, `SHA256SUMS`, every listed
 * artifact's hash, and the manifest signature with the app's embedded keys. The manifest/signature comparison is
 * retried for up to 2 minutes (release-ci §3.2).
 */
internal class VerifyPublic(private val env: ReleaseEnvironment) {
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL) // NORMAL never follows https -> http
        .connectTimeout(Duration.ofSeconds(TimeoutSeconds))
        .build()

    fun run(args: List<String>) {
        val options = Options.parse(args, setOf("version", "dist", "repo"))
        val version = ReleaseVersion.parse(options.required("version"))
        val dist = env.workingDir.resolve(options.required("dist"))
        val base = options.optional("repo")?.let(::repositoryUrl) ?: baseUri()
        val latest = "$base/releases/latest/download/"
        val tagged = "$base/releases/download/v${version.text}/"
        listOf(ManifestName, SignatureName).forEach { name ->
            val local = readLocal(dist, name)
            listOf(latest, tagged).forEach { prefix ->
                retrying {
                    if (!download(prefix + name, local.size.toLong()).contentEquals(local)) {
                        fail("published $name at ${prefix + name} differs from dist/$name")
                    }
                }
                env.stdout.println("OK: ${prefix + name}")
            }
        }
        val manifest = verifyManifest(readLocal(dist, ManifestName), readLocal(dist, SignatureName), version)
        val localSums = readLocal(dist, Checksums.FileName)
        if (!download(tagged + Checksums.FileName, localSums.size.toLong()).contentEquals(localSums)) {
            fail("published ${Checksums.FileName} differs from dist/")
        }
        val sums = Checksums.parse(localSums.decodeToString())
        checkManifestAgainstSums(manifest, sums, version)
        sums.forEach { (name, hash) ->
            if (downloadSha256(tagged + name) != hash) fail("published $name does not match ${Checksums.FileName}")
            env.stdout.println("OK: ${tagged + name}")
        }
        env.stdout.println("verify-public OK: v${version.text}, ${sums.size} artifact(s), manifest signature valid")
    }

    /**
     * release-ci §3.2: right after publishing, `releases/latest` can still point at the previous release (or 404) for
     * a while, so the manifest/signature comparison is retried for [ReleaseEnvironment.publicRetryWindow].
     */
    private fun retrying(check: () -> Unit) {
        val deadline = System.nanoTime() + env.publicRetryWindow.toNanos()
        while (true) {
            try {
                check()
                return
            } catch (e: CheckException) {
                waitOrRethrow(deadline, e)
            } catch (e: java.io.IOException) {
                waitOrRethrow(deadline, e)
            }
        }
    }

    private fun waitOrRethrow(deadline: Long, cause: Exception) {
        if (System.nanoTime() + env.publicRetryInterval.toNanos() > deadline) throw cause
        env.stdout.println("not yet: ${cause.message}; retrying in ${env.publicRetryInterval.seconds} s")
        Thread.sleep(env.publicRetryInterval.toMillis())
    }

    /** release-ci §3.5: `--repo <owner>/<name>` (rehearsal repository, from `TELVY_RELEASE_REPO` in publish.sh). */
    private fun repositoryUrl(repo: String): String {
        if (!RepositoryName.matches(repo)) usageError("--repo must be <owner>/<name>")
        return "https://github.com/$repo"
    }

    private fun baseUri(): String {
        val base = env.releaseBaseUrl.trimEnd('/')
        val uri = URI(base)
        val loopback = uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")
        if (uri.scheme != "https" && !loopback) fail("release base URL must be https")
        return base
    }

    private fun verifyManifest(json: ByteArray, sig: ByteArray, version: ReleaseVersion): UpdateManifest {
        val keys = env.embeddedPublicKeys.map { Base64.decode(it) }
        if (keys.isEmpty()) fail("UpdateTrust.PUBLIC_KEYS is empty")
        val manifest = when (val result = ManifestVerifier.verify(json, sig, keys)) {
            is AppResult.Failure -> fail("manifest rejected with the embedded keys: ${result.error.message}")
            is AppResult.Success -> result.value
        }
        if (manifest.version != version.text) fail("manifest version is ${manifest.version}, not ${version.text}")
        env.stdout.println("OK: manifest signature verifies with the embedded key(s)")
        return manifest
    }

    private fun checkManifestAgainstSums(manifest: UpdateManifest, sums: Map<String, String>, version: ReleaseVersion) {
        val prefix = "${UpdateEndpoints.ARTIFACT_URL_PREFIX}v${version.text}/"
        manifest.artifacts.forEach { artifact ->
            val name = artifact.url.removePrefix(prefix)
            if (!artifact.url.startsWith(prefix)) fail("manifest artifact URL is outside the v${version.text} release")
            if (sums[name] != artifact.sha256) fail("manifest SHA-256 of $name does not match ${Checksums.FileName}")
        }
    }

    private fun readLocal(dist: Path, name: String): ByteArray {
        val file = dist.resolve(name)
        if (!Files.isRegularFile(file)) fail("missing dist/$name")
        return Files.readAllBytes(file)
    }

    private fun request(url: String): HttpRequest =
        HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(TimeoutMinutes)).GET().build()

    /** Small file; [expectedSize] + 1 bytes are enough to detect a difference. */
    private fun download(url: String, expectedSize: Long): ByteArray {
        val response = client.send(request(url), HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            if (response.statusCode() != HttpOk) fail("HTTP ${response.statusCode()} for $url")
            return body.readNBytes((expectedSize + 1).toInt())
        }
    }

    private fun downloadSha256(url: String): String {
        val response = client.send(request(url), HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            if (response.statusCode() != HttpOk) fail("HTTP ${response.statusCode()} for $url")
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BufferBytes)
            var total = 0L
            while (true) {
                val read = body.read(buffer)
                if (read < 0) break
                total += read
                if (total > ManifestVerifier.MAX_ARTIFACT_BYTES) fail("$url is larger than the updater limit")
                digest.update(buffer, 0, read)
            }
            return digest.digest().toHex()
        }
    }

    internal companion object {
        val RepositoryName = Regex("""[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}""")
        const val ManifestName = "telvy-update.json"
        const val SignatureName = "telvy-update.json.sig"
        private const val HttpOk = 200
        private const val BufferBytes = 1 shl 16
        private const val TimeoutSeconds = 30L
        private const val TimeoutMinutes = 10L
    }
}
