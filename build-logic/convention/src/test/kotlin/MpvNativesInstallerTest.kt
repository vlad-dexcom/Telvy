import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * player-mpv AC-7 / AC-32: `prepareMpvNatives` verifies SHA-256 + size before extracting, rejects unsafe archive
 * entries, and serves the second build from the cache. Archives are crafted here and served by a local fixture
 * (no network).
 */
class MpvNativesInstallerTest {
    private val tmp = Files.createTempDirectory("mpv-natives-test").toFile()
    private val url = "https://github.com/vlad-dexcom/Telvy/releases/download/x/libmpv-macos-arm64.tar.gz"

    private fun entry(archive: ByteArray, sha: String = sha256(archive), size: Long = archive.size.toLong()) =
        MpvNativesEntry("macos-arm64", url, sha, size, "libmpv.2.dylib", "0.42.0")

    private val resigned = mutableListOf<String>()
    private var resignSuffix = ""

    private fun installer(archive: ByteArray, opened: MutableList<URI> = mutableListOf()) =
        MpvNativesInstaller(
            File(tmp, "cache"),
            resignMachO = { file ->
                resigned += file.name
                file.appendText(resignSuffix)
            },
        ) { uri ->
            opened += uri
            ByteArrayInputStream(archive)
        }

    private fun install(archive: ByteArray, entry: MpvNativesEntry = entry(archive)): File {
        val dest = File(tmp, "out")
        installer(archive).install(entry, dest, File(tmp, "res/mpv-natives.sha256"))
        return dest
    }

    @Test
    fun ac7ValidArchiveIsExtractedWithManifest() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()), TarEntry("licenses/mpv", "GPL".toByteArray()))
        val dest = install(archive)
        assertEquals("lib", File(dest, "libmpv.2.dylib").readText())
        val manifest = File(tmp, "res/mpv-natives.sha256").readLines()
        assertEquals(listOf("# platform=macos-arm64", "# mpv=0.42.0", "# library=libmpv.2.dylib"), manifest.take(3))
        assertEquals("${sha256("lib".toByteArray())}  libmpv.2.dylib", manifest[3])
        assertEquals("${sha256("GPL".toByteArray())}  licenses/mpv", manifest[4])
    }

    /** AC-33: macOS dylibs get jpackage's ad-hoc re-sign before hashing, so the packaged app image still verifies. */
    @Test
    fun ac33MacDylibsAreResignedBeforeTheManifest() {
        resignSuffix = "+signed"
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()), TarEntry("licenses/mpv", "GPL".toByteArray()))
        install(archive)
        assertEquals(listOf("libmpv.2.dylib"), resigned)
        val manifest = File(tmp, "res/mpv-natives.sha256").readLines()
        assertEquals("${sha256("lib+signed".toByteArray())}  libmpv.2.dylib", manifest[3])
    }

    @Test
    fun ac33NonMacNativesAreNotResigned() {
        val archive = tarGz(TarEntry("libmpv-2.dll", "lib".toByteArray()))
        val entry = MpvNativesEntry("windows-x64", url, sha256(archive), archive.size.toLong(), "libmpv-2.dll", "0.42.0")
        install(archive, entry)
        assertEquals(emptyList(), resigned)
    }

    @Test
    fun ac7Sha256MismatchFailsBeforeExtraction() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()))
        assertFailsWith<NativesVerificationException> { install(archive, entry(archive, sha = "0".repeat(64))) }
        assertFalse(File(tmp, "out").exists())
    }

    @Test
    fun ac7SizeMismatchFails() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()))
        assertFailsWith<NativesVerificationException> { install(archive, entry(archive, size = archive.size + 1L)) }
        assertFalse(File(tmp, "out").exists())
    }

    @Test
    fun ac7ParentTraversalIsRejected() {
        val archive = tarGz(TarEntry("../evil.dylib", "x".toByteArray()))
        assertFailsWith<NativesVerificationException> { install(archive) }
        assertFalse(File(tmp, "evil.dylib").exists())
    }

    @Test
    fun ac7AbsolutePathIsRejected() {
        assertFailsWith<NativesVerificationException> { install(tarGz(TarEntry("/tmp/evil.dylib", "x".toByteArray()))) }
    }

    @Test
    fun ac7SymlinkIsRejected() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", ByteArray(0), type = '2', link = "/usr/lib/libmpv.dylib"))
        assertFailsWith<NativesVerificationException> { install(archive) }
    }

    @Test
    fun ac7HardlinkIsRejected() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", ByteArray(0), type = '1', link = "other"))
        assertFailsWith<NativesVerificationException> { install(archive) }
    }

    @Test
    fun ac7PaxLinkpathIsRejected() {
        val pax = paxRecord("linkpath", "/etc/passwd")
        val archive = tarGz(TarEntry("PaxHeader", pax, type = 'x'), TarEntry("libmpv.2.dylib", "x".toByteArray()))
        assertFailsWith<NativesVerificationException> { install(archive) }
    }

    @Test
    fun ac7PaxPathTraversalIsRejected() {
        val pax = paxRecord("path", "../evil.dylib")
        val archive = tarGz(TarEntry("PaxHeader", pax, type = 'x'), TarEntry("libmpv.2.dylib", "x".toByteArray()))
        assertFailsWith<NativesVerificationException> { install(archive) }
        assertFalse(File(tmp, "evil.dylib").exists())
    }

    @Test
    fun ac7MissingLibraryFails() {
        assertFailsWith<NativesVerificationException> { install(tarGz(TarEntry("other.dylib", "x".toByteArray()))) }
    }

    @Test
    fun ac7NonHttpsUrlIsRejected() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()))
        val opened = mutableListOf<URI>()
        val http = entry(archive).copy(url = "http://example.com/libmpv.tar.gz")
        assertFailsWith<NativesVerificationException> { installer(archive, opened).fetch(http) }
        assertTrue(opened.isEmpty())
    }

    @Test
    fun ac32SecondFetchIsServedFromCacheWithoutNetwork() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()))
        val opened = mutableListOf<URI>()
        installer(archive, opened).fetch(entry(archive))
        installer(archive, opened).fetch(entry(archive))
        assertEquals(1, opened.size)
    }

    @Test
    fun ac32TamperedCacheIsDownloadedAgain() {
        val archive = tarGz(TarEntry("libmpv.2.dylib", "lib".toByteArray()))
        val opened = mutableListOf<URI>()
        installer(archive, opened).fetch(entry(archive)).writeText("tampered")
        installer(archive, opened).fetch(entry(archive))
        assertEquals(2, opened.size)
    }

    @Test
    fun lockFileParsesPlatformsAndRejectsUnknownSyntax() {
        val lock = MpvNativesLock.parse(
            """
            mpv = "0.42.0" # comment
            [platforms.linux-x64]
            url = "https://x/y.tar.gz"
            sha256 = "ABC"
            size = 12
            library = "libmpv.so.2"
            mpv = "0.42.0"
            """.trimIndent(),
        )
        val entry = lock.platform("linux-x64")
        assertEquals("abc", entry.sha256)
        assertEquals(12L, entry.size)
        assertFailsWith<IllegalStateException> { lock.platform("macos-arm64") }
        assertFailsWith<IllegalStateException> { MpvNativesLock.parse("url = https://unquoted") }
    }

    @Test
    fun supportedPlatformWithoutLockEntryHasNoNatives() {
        val lock = MpvNativesLock.parse("[platforms.macos-arm64]\nurl = \"https://x/y.tar.gz\"\n")
        assertEquals("macos-arm64", lock.nativesPlatform("macos-arm64"))
        assertNull(lock.nativesPlatform("linux-x64"))
        assertNull(lock.nativesPlatform("windows-x64"))
        assertNull(lock.nativesPlatform(null))
    }

    /** Windows/Linux before their natives are locked: the task succeeds with empty outputs and never downloads. */
    @Test
    fun prepareTaskOnPlatformWithoutLockEntryProducesEmptyOutputs() {
        val project = org.gradle.testfixtures.ProjectBuilder.builder().withProjectDir(File(tmp, "project")).build()
        val lock = File(tmp, "natives.lock.toml").apply {
            writeText("[platforms.macos-arm64]\nurl = \"https://x/y.tar.gz\"\nsha256 = \"00\"\nsize = 1\n")
        }
        val task = project.tasks.register("prepare", PrepareMpvNativesTask::class.java) {
            lockFile.set(lock)
            platform.set("linux-x64")
            cacheDir.set(File(tmp, "cache"))
            nativesDir.set(File(tmp, "natives"))
            manifestResourcesDir.set(File(tmp, "resources"))
        }.get()
        task.prepare()
        assertTrue(File(tmp, "natives").isDirectory)
        assertEquals(emptyList(), File(tmp, "natives").list().orEmpty().toList())
        assertFalse(File(tmp, "resources").exists())
        assertFalse(File(tmp, "cache").exists())
    }

    @Test
    fun currentPlatformMapsSupportedOsArchOnly() {
        assertEquals("macos-arm64", MpvNativesLock.currentPlatform("Mac OS X", "aarch64"))
        assertEquals("windows-x64", MpvNativesLock.currentPlatform("Windows 11", "amd64"))
        assertEquals("linux-x64", MpvNativesLock.currentPlatform("Linux", "x86_64"))
        assertNull(MpvNativesLock.currentPlatform("Linux", "aarch64"))
        assertNull(MpvNativesLock.currentPlatform("FreeBSD", "amd64"))
    }

    private class TarEntry(val name: String, val data: ByteArray, val type: Char = '0', val link: String = "")

    private fun tarGz(vararg entries: TarEntry): ByteArray {
        val tar = ByteArrayOutputStream()
        for (e in entries) {
            val header = ByteArray(BLOCK)
            fun put(offset: Int, value: String) = value.toByteArray().copyInto(header, offset)
            put(0, e.name)
            put(100, "0000644")
            put(108, "0000000")
            put(116, "0000000")
            put(124, "%011o".format(e.data.size))
            put(136, "00000000000")
            header[156] = e.type.code.toByte()
            put(157, e.link)
            put(257, "ustar")
            put(263, "00")
            "        ".toByteArray().copyInto(header, 148)
            put(148, "%06o".format(header.sumOf { it.toInt() and 0xff }) + "\u0000 ")
            tar.write(header)
            tar.write(e.data)
            tar.write(ByteArray((BLOCK - e.data.size % BLOCK) % BLOCK))
        }
        tar.write(ByteArray(BLOCK * 2))
        return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(tar.toByteArray()) } }
            .toByteArray()
    }

    private fun paxRecord(key: String, value: String): ByteArray {
        val body = " $key=$value\n"
        var length = body.length + 1
        while ("$length$body".length != length) length = "$length$body".length
        return "$length$body".toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val BLOCK = 512
    }
}
