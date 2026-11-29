package tv.telvy.player.mpv

import com.sun.jna.Pointer
import org.junit.Assume.assumeTrue
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Natives verification and loader security: AC-8, AC-9, AC-10, AC-11, AC-25. */
@Suppress("TooManyFunctions") // one function per AC case
class MpvNativesTest {
    private val dir: Path = Files.createTempDirectory("natives")

    private fun createNatives(): NativesManifest {
        dir.resolve("libmpv.2.dylib").writeBytes(byteArrayOf(1, 2, 3))
        dir.resolve("licenses").createDirectories().resolve("mpv").writeText("GPL")
        val files = listOf("libmpv.2.dylib", "licenses/mpv").associateWith { MpvNatives.sha256(dir.resolve(it)) }
        return NativesManifest("macos-arm64", "0.42.0", "libmpv.2.dylib", files)
    }

    /** Records every load; returns a stub that reports [apiVersion]. */
    private class SpyLoader(private val apiVersion: Long = 2L shl 16) : MpvLibraryLoader {
        val loaded = mutableListOf<Path>()

        override fun load(library: Path): MpvLib {
            loaded.add(library)
            return stubLib(apiVersion)
        }
    }

    @Test
    fun ac8VerifyAcceptsExactManifest() {
        assertTrue(MpvNatives.verify(dir, createNatives()))
    }

    @Test
    fun ac8MissingFileFailsVerification() {
        val manifest = createNatives()
        Files.delete(dir.resolve("licenses/mpv"))
        assertFalse(MpvNatives.verify(dir, manifest))
    }

    @Test
    fun ac8ExtraFileFailsVerification() {
        val manifest = createNatives()
        dir.resolve("libinjected.dylib").writeText("evil")
        assertFalse(MpvNatives.verify(dir, manifest))
    }

    @Test
    fun ac8ChangedFileFailsVerification() {
        val manifest = createNatives()
        dir.resolve("libmpv.2.dylib").writeBytes(byteArrayOf(9))
        assertFalse(MpvNatives.verify(dir, manifest))
    }

    @Test
    fun ac8SymlinkFailsVerification() {
        val manifest = createNatives()
        val outside = Files.createTempFile("outside", ".dylib").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        Files.delete(dir.resolve("libmpv.2.dylib"))
        Files.createSymbolicLink(dir.resolve("libmpv.2.dylib"), outside)
        assertFalse(MpvNatives.verify(dir, manifest))
    }

    @Test
    fun ac8TamperedNativesAreNotLoaded() {
        val manifest = createNatives()
        dir.resolve("libmpv.2.dylib").writeBytes(byteArrayOf(9))
        val spy = SpyLoader()
        val result = MpvRuntime.load(dir, "macos-arm64", manifest, spy)
        assertEquals(MpvLoadResult.Unavailable(MpvLoadResult.Reason.NativesTampered), result)
        assertTrue(spy.loaded.isEmpty())
    }

    @Test
    fun ac8MissingNativesAreNotLoaded() {
        val manifest = createNatives()
        val spy = SpyLoader()
        val result = MpvRuntime.load(dir.resolve("nope"), "macos-arm64", manifest, spy)
        assertEquals(MpvLoadResult.Unavailable(MpvLoadResult.Reason.NativesMissing), result)
        assertTrue(spy.loaded.isEmpty())
    }

    @Test
    fun ac9DecoyOnSearchPathsIsNeverLoaded() {
        val manifest = createNatives()
        val decoyDir = Files.createTempDirectory("decoy")
        listOf("libmpv.2.dylib", "libmpv.so.2", "libmpv-2.dll", "libmpv.dylib").forEach {
            decoyDir.resolve(it).writeText("decoy")
        }
        val saved = listOf("java.library.path", "jna.library.path").associateWith { System.getProperty(it) }
        try {
            saved.keys.forEach { System.setProperty(it, decoyDir.toString()) }
            val spy = SpyLoader()
            val empty = Files.createTempDirectory("empty")
            val result = MpvRuntime.load(empty, "macos-arm64", manifest, spy)
            assertEquals(MpvLoadResult.Unavailable(MpvLoadResult.Reason.NativesMissing), result)
            assertTrue(spy.loaded.isEmpty())
            // Verified natives are loaded by absolute path inside the natives dir, never by name.
            assertIs<MpvLoadResult.Loaded>(MpvRuntime.load(dir, "macos-arm64", manifest, spy))
            assertEquals(listOf(dir.resolve("libmpv.2.dylib").toAbsolutePath()), spy.loaded)
            assertTrue(spy.loaded.single().isAbsolute)
            assertEquals("true", System.getProperty("jna.nosys"))
        } finally {
            saved.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
        }
    }

    @Test
    fun ac10ApiMajorMismatchIsUnavailable() {
        val manifest = createNatives()
        val result = MpvRuntime.load(dir, "macos-arm64", manifest, SpyLoader(apiVersion = 3L shl 16))
        assertEquals(MpvLoadResult.Unavailable(MpvLoadResult.Reason.ApiVersionMismatch), result)
    }

    @Test
    fun ac25UnsupportedPlatformDoesNotTouchJna() {
        val spy = SpyLoader()
        assertNull(MpvNatives.platformId("Linux", "aarch64"))
        assertNull(MpvNatives.platformId("Windows 11", "aarch64"))
        assertNull(MpvNatives.platformId("SunOS", "amd64"))
        assertEquals("linux-x64", MpvNatives.platformId("Linux", "amd64"))
        val result = MpvRuntime.load(dir, null, createNatives(), spy)
        assertEquals(MpvLoadResult.Unavailable(MpvLoadResult.Reason.UnsupportedPlatform), result)
        assertTrue(spy.loaded.isEmpty())
    }

    @Test
    fun ac11GradlePreparedNativesLoadWithLockedVersion() {
        val manifest = NativesManifest.bundled()
        assumeTrue("No libmpv natives for this OS/arch (spec §4.7): AC-11 runs on macOS arm64", manifest != null)
        val result = MpvRuntime.load()
        assertIs<MpvLoadResult.Loaded>(result)
        val lockedMpv = lockValue("mpv")
        assertTrue(result.runtime.mpvVersion.contains(lockedMpv), "${result.runtime.mpvVersion} vs $lockedMpv")
        assertEquals(lockedMpv, manifest!!.mpvVersion)
        assertEquals("true", System.getProperty("jna.nosys"))
    }

    companion object {
        /** Top-level value from player/mpv/natives.lock.toml (tests run with the module dir as working dir). */
        internal fun lockValue(key: String): String = Paths.get("natives.lock.toml").toFile().readLines()
            .first { it.startsWith("$key = ") }.substringAfter('"').substringBefore('"')

        /** An [MpvLib] whose only behaviour is the API version and a dummy version string. */
        internal fun stubLib(apiVersion: Long): MpvLib = Proxy.newProxyInstance(
            MpvLib::class.java.classLoader,
            arrayOf(MpvLib::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "mpv_client_api_version" -> apiVersion
                "mpv_create" -> Pointer(1)
                "mpv_initialize", "mpv_set_option_string" -> 0
                "mpv_get_property_string" -> com.sun.jna.Memory(16).apply { setString(0, "mpv v0.42.0") }
                else -> null
            }
        } as MpvLib
    }
}
