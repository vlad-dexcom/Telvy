package tv.telvy.player.mpv

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** AC-33 (packaged layout smoke, current OS) and AC-35 (licenses + corresponding sources pinned). */
class MpvNativesPackagingTest {
    private companion object {
        val REQUIRED_KEYS = listOf(
            "url", "sha256", "size", "library", "mpv", "ffmpeg", "recipe", "licenses", "sources", "sources_sha256",
        )
    }

    private val lock = File("natives.lock.toml").readLines()

    private fun platforms(): Map<String, Map<String, String>> {
        val result = linkedMapOf<String, MutableMap<String, String>>()
        var current: String? = null
        for (line in lock.map { it.trim() }) {
            val table = line.removeSurrounding("[platforms.", "]").takeIf { it != line }
            when {
                line.startsWith("#") || line.isEmpty() -> Unit
                table != null -> current = table
                current != null -> result.getOrPut(current) { linkedMapOf() }[line.substringBefore('=').trim()] =
                    line.substringAfter('=').trim().trim('"')
            }
        }
        return result
    }

    @Test
    fun ac35EveryLockEntryPinsSourcesLicensesAndHashes() {
        val entries = platforms()
        assertTrue(entries.keys.containsAll(listOf("macos-arm64", "macos-x64")), entries.keys.toString())
        entries.forEach { (platform, values) ->
            REQUIRED_KEYS.forEach { key -> assertTrue(!values[key].isNullOrBlank(), "$platform lacks $key") }
            assertTrue(values.getValue("sha256").matches(Regex("[0-9a-f]{64}")), platform)
            assertTrue(values.getValue("sources_sha256").matches(Regex("[0-9a-f]{64}")), platform)
            assertTrue(values.getValue("url").startsWith("https://github.com/vlad-dexcom/Telvy/releases/download/"))
            assertTrue(values.getValue("sources").startsWith("https://github.com/vlad-dexcom/Telvy/releases/download/"))
        }
    }

    @Test
    fun ac35NativesShipLicenseTextsOfEveryBundledLibrary() {
        requireRuntime()
        val licenses = Paths.get(System.getProperty("telvy.mpv.nativesDir"), "licenses").toFile()
        val names = licenses.list().orEmpty().toList()
        listOf("mpv", "ffmpeg", "libplacebo", "dav1d", "libass", "freetype", "fribidi", "harfbuzz").forEach { lib ->
            assertTrue(names.any { it.startsWith("$lib-") }, "no license text for $lib in $names")
        }
        assertTrue(File(licenses.parentFile, "SOURCES.lock").isFile)
    }

    /** Spec §7 decision 8: committed fixtures and probe clips match their SHA256SUMS manifests exactly. */
    @Test
    fun fixturesMatchTheirManifests() {
        val dirs = listOf("src/desktopTest/resources/fixtures", "src/desktopMain/resources/tv/telvy/player/mpv/probe")
        for (dir in dirs) {
            val sums = File(dir, "SHA256SUMS").readLines().filter { it.isNotBlank() }
                .associate { it.substringAfter("  ") to it.substringBefore("  ") }
            val files = File(dir).list().orEmpty().filter { it != "SHA256SUMS" }.toSet()
            assertEquals(files, sums.keys, dir)
            sums.forEach { (name, sha) -> assertEquals(sha, MpvNatives.sha256(File(dir, name).toPath()), "$dir/$name") }
        }
    }

    /**
     * AC-33 on the current OS: the natives copied to `<app resources>/natives/mpv` (the Compose Desktop packaged
     * layout, `compose.application.resources.dir`) verify against the bundled manifest and load in a fresh JVM.
     */
    @Test
    fun ac33PackagedLayoutLoads() {
        requireRuntime()
        val resources = Files.createTempDirectory("app-resources").toFile()
        val target = File(resources, "natives/mpv")
        File(System.getProperty("telvy.mpv.nativesDir")).copyRecursively(target)
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val process = ProcessBuilder(
            java,
            "-cp",
            System.getProperty("java.class.path"),
            "-Dcompose.application.resources.dir=${resources.absolutePath}",
            PackagedLoadMain::class.java.name,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertTrue(output.contains("Loaded"), output)
        // Tampering with the packaged copy is detected.
        File(target, "SOURCES.lock").appendText("x")
        val tampered = ProcessBuilder(
            java,
            "-cp",
            System.getProperty("java.class.path"),
            "-Dcompose.application.resources.dir=${resources.absolutePath}",
            PackagedLoadMain::class.java.name,
        ).redirectErrorStream(true).start()
        val tamperedOutput = tampered.inputStream.bufferedReader().readText()
        assertTrue(tampered.waitFor(60, TimeUnit.SECONDS))
        assertEquals(
            "Unavailable(reason=NativesTampered)",
            tamperedOutput.lines().first { it.startsWith("Unavailable") }
        )
    }
}

object PackagedLoadMain {
    @JvmStatic
    fun main(args: Array<String>) {
        println(
            when (val result = MpvRuntime.load()) {
                is MpvLoadResult.Loaded -> "Loaded ${result.runtime.mpvVersion}"
                is MpvLoadResult.Unavailable -> result.toString()
            },
        )
    }
}
