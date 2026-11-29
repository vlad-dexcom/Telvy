import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.GZIPInputStream

/**
 * Build-time half of the natives supply chain (spec player-mpv §3.6, AC-7, AC-32): download over HTTPS into a
 * content-addressed cache, verify SHA-256 + size BEFORE extraction, extract a tar.gz rejecting `..`, absolute paths and
 * links, and write the `mpv-natives.sha256` manifest that the runtime re-verifies.
 */
class MpvNativesInstaller(
    private val cacheDir: File,
    /** Re-signs one macOS Mach-O in place; replaced by a recorder in tests (fixtures are not real Mach-O files). */
    private val resignMachO: (File) -> Unit = ::adHocResign,
    /** Opens an `https` URL; replaced by a local fixture in tests (no network). */
    private val open: (URI) -> InputStream = ::httpsGet,
) {
    /** Returns the verified archive, downloading it only when the cache has no verified copy. */
    fun fetch(entry: MpvNativesEntry): File {
        val uri = URI(entry.url)
        if (uri.scheme != "https") throw NativesVerificationException("natives URL must be https: ${entry.platform}")
        val cached = File(cacheDir, "${entry.sha256}/${uri.path.substringAfterLast('/')}")
        if (cached.isFile && matches(cached, entry)) return cached
        cached.parentFile.mkdirs()
        val tmp = File.createTempFile("download", ".part", cached.parentFile)
        try {
            open(uri).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!matches(tmp, entry)) {
                throw NativesVerificationException(
                    "SHA-256/size of the ${entry.platform} natives do not match natives.lock.toml",
                )
            }
            Files.move(tmp.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
        return cached
    }

    /** [fetch] + verify + [extract] into [destination] (emptied first) + manifest; returns manifest lines. */
    fun install(entry: MpvNativesEntry, destination: File, manifest: File) {
        val archive = fetch(entry)
        // The cache directory is writable by the user: verify and extract one private copy, so the bytes that were
        // hashed are exactly the bytes that are extracted (no check-then-use race on the cached file).
        val private = File.createTempFile("natives", ".tar.gz", destination.parentFile.apply { mkdirs() })
        try {
            archive.copyTo(private, overwrite = true)
            if (!matches(private, entry)) throw NativesVerificationException("cached natives changed: ${entry.platform}")
            destination.deleteRecursively()
            destination.mkdirs()
            extract(private, destination)
        } finally {
            private.delete()
        }
        if (!File(destination, entry.library).isFile) {
            throw NativesVerificationException("${entry.library} missing in the ${entry.platform} natives")
        }
        // jpackage (createDistributable, even unsigned) runs `codesign --remove-signature` + `codesign -s -` on every
        // .dylib of the app image. Doing the same deterministic re-sign here makes that a no-op, so the manifest
        // below still matches the packaged bytes (otherwise the runtime check rejects them as NativesTampered).
        if (entry.platform.startsWith("macos")) {
            destination.walkTopDown().filter { it.isFile && it.name.endsWith(".dylib") }.forEach(resignMachO)
        }
        manifest.parentFile.mkdirs()
        manifest.writeText(manifestText(entry, destination))
    }

    companion object {
        const val MANIFEST_NAME = "mpv-natives.sha256"

        fun matches(file: File, entry: MpvNativesEntry): Boolean =
            file.length() == entry.size && sha256(file) == entry.sha256

        fun sha256(file: File): String = file.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * `# key=value` header lines (platform, mpv version, library) followed by `<sha256>  <relative/path>` for
         * every file, sorted, `/`-separated.
         */
        fun manifestText(entry: MpvNativesEntry, dir: File): String = buildString {
            append("# platform=").append(entry.platform).append('\n')
            append("# mpv=").append(entry.mpvVersion).append('\n')
            append("# library=").append(entry.library).append('\n')
            dir.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(dir).invariantSeparatorsPath to it }
                .sortedBy { it.first }
                .forEach { (path, file) -> append(sha256(file)).append("  ").append(path).append('\n') }
        }

        /** Extracts a gzip'ed ustar/pax archive; only regular files and directories are accepted. */
        fun extract(archive: File, destination: File) {
            val root = destination.canonicalFile
            GZIPInputStream(archive.inputStream().buffered()).use { input ->
                var paxPath: String? = null
                while (true) {
                    val header = input.readNBytes(BLOCK)
                    if (header.size < BLOCK || header.all { it == 0.toByte() }) break
                    val name = paxPath ?: (prefix(header) + cString(header, 0, 100))
                    paxPath = null
                    val size = cString(header, 124, 12).trim().ifEmpty { "0" }.toLong(8)
                    val type = header[156].toInt().toChar()
                    when (type) {
                        '0', '\u0000' -> {
                            val target = safeTarget(root, name)
                            target.parentFile.mkdirs()
                            target.outputStream().use { out -> copyExactly(input, out, size) }
                            skipPadding(input, size)
                        }
                        '5' -> {
                            safeTarget(root, name).mkdirs()
                            skipFully(input, size + padding(size))
                        }
                        'x' -> {
                            val data = readExactly(input, size)
                            skipPadding(input, size)
                            val records = parsePax(data)
                            if ("linkpath" in records) throw NativesVerificationException("archive contains a link")
                            paxPath = records["path"]
                        }
                        'g' -> skipFully(input, size + padding(size))
                        else -> throw NativesVerificationException("archive entry type '$type' is not allowed: $name")
                    }
                }
            }
        }

        private fun safeTarget(root: File, rawName: String): File {
            val name = rawName.removePrefix("./")
            val bad = name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || name.contains(':') ||
                name.split('/', '\\').any { it == ".." }
            if (bad) throw NativesVerificationException("unsafe archive path: $rawName")
            val target = File(root, name).canonicalFile
            if (!target.toPath().startsWith(root.toPath())) {
                throw NativesVerificationException("unsafe archive path: $rawName")
            }
            return target
        }

        private fun prefix(header: ByteArray): String {
            val magic = cString(header, 257, 6)
            val prefix = if (magic.startsWith("ustar")) cString(header, 345, 155) else ""
            return if (prefix.isEmpty()) "" else "$prefix/"
        }

        private fun cString(bytes: ByteArray, offset: Int, length: Int): String {
            var end = offset
            while (end < offset + length && bytes[end] != 0.toByte()) end++
            return String(bytes, offset, end - offset, Charsets.UTF_8)
        }

        private fun parsePax(data: ByteArray): Map<String, String> {
            val result = mutableMapOf<String, String>()
            var pos = 0
            while (pos < data.size) {
                val space = (pos until data.size).firstOrNull { data[it] == ' '.code.toByte() } ?: break
                val length = String(data, pos, space - pos, Charsets.UTF_8).toIntOrNull() ?: break
                if (length <= 0 || pos + length > data.size) break
                val record = String(data, space + 1, pos + length - space - 2, Charsets.UTF_8)
                result[record.substringBefore('=')] = record.substringAfter('=')
                pos += length
            }
            return result
        }

        private fun padding(size: Long): Long = (BLOCK - size % BLOCK) % BLOCK

        private fun skipPadding(input: InputStream, size: Long) = skipFully(input, padding(size))

        private fun skipFully(input: InputStream, count: Long) {
            var left = count
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) {
                    if (input.read() < 0) throw NativesVerificationException("truncated archive")
                    left--
                } else {
                    left -= skipped
                }
            }
        }

        private fun readExactly(input: InputStream, size: Long): ByteArray {
            val out = ByteArrayOutputStream()
            copyExactly(input, out, size)
            return out.toByteArray()
        }

        private fun copyExactly(input: InputStream, out: java.io.OutputStream, size: Long) {
            val buffer = ByteArray(1 shl 16)
            var left = size
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw NativesVerificationException("truncated archive")
                out.write(buffer, 0, read)
                left -= read
            }
        }

        private const val BLOCK = 512
    }
}

class NativesVerificationException(message: String) : RuntimeException(message)

/** The ad-hoc re-sign jpackage applies to an unsigned app image's dylibs; identical input gives identical bytes. */
private fun adHocResign(file: File) {
    for (args in listOf(listOf("--remove-signature"), listOf("-s", "-"))) {
        val process = ProcessBuilder(listOf("/usr/bin/codesign") + args + file.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) {
            throw NativesVerificationException("codesign ${args.first()} failed for ${file.name}: ${output.trim()}")
        }
    }
}

private fun httpsGet(uri: URI): InputStream {
    require(uri.scheme == "https")
    val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL) // NORMAL never follows https -> http
        .connectTimeout(Duration.ofSeconds(30))
        .build()
    val response = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
    if (response.statusCode() == 200) return response.body()
    response.body().close()
    // While vlad-dexcom/Telvy is private, release assets need a token (GH_TOKEN/GITHUB_TOKEN, e.g. `gh auth token`).
    // The token only goes to api.github.com and is never logged; the result is still SHA-256-verified by the caller.
    val token = System.getenv("GH_TOKEN") ?: System.getenv("GITHUB_TOKEN")
    if (response.statusCode() == 404 && token != null) githubAssetUri(client, uri, token)?.let { asset ->
        val download = client.send(
            HttpRequest.newBuilder(asset).header("Authorization", "Bearer $token")
                .header("Accept", "application/octet-stream").GET().build(),
            HttpResponse.BodyHandlers.ofInputStream(),
        )
        if (download.statusCode() == 200) return download.body()
        download.body().close()
    }
    throw NativesVerificationException(
        "natives download failed: HTTP ${response.statusCode()} (private repository? set GH_TOKEN)",
    )
}

/** `https://github.com/<o>/<r>/releases/download/<tag>/<name>` → the API asset URL, or null. */
private fun githubAssetUri(client: HttpClient, uri: URI, token: String): URI? {
    val parts = uri.path.trim('/').split('/')
    if (uri.host != "github.com" || parts.size != 6 || parts[2] != "releases" || parts[3] != "download") return null
    val (owner, repo, tag, name) = listOf(parts[0], parts[1], parts[4], parts[5])
    val release = client.send(
        HttpRequest.newBuilder(URI("https://api.github.com/repos/$owner/$repo/releases/tags/$tag"))
            .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json").GET().build(),
        HttpResponse.BodyHandlers.ofString(),
    )
    if (release.statusCode() != 200) return null
    // Minimal JSON scan: the asset object containing "name":"<name>" carries its API "url" just before it.
    val body = release.body()
    val nameAt = body.indexOf("\"name\":\"$name\"").takeIf { it >= 0 } ?: return null
    val urlKey = body.lastIndexOf("\"url\":\"https://api.github.com/repos/$owner/$repo/releases/assets/", nameAt)
    if (urlKey < 0) return null
    val start = urlKey + "\"url\":\"".length
    return URI(body.substring(start, body.indexOf('"', start)))
}
