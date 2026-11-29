package tv.telvy.player.mpv

import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** AC-12: the §3.2 option set (pinned to mpv [MpvOptions.PINNED_MPV]) is applied and no config/script is read. */
class MpvOptionsTest {
    private fun runtime(): MpvRuntime {
        assumeTrue("No libmpv natives for this OS/arch (spec §4.7)", NativesManifest.bundled() != null)
        return (MpvRuntime.load() as MpvLoadResult.Loaded).runtime
    }

    private fun normalize(value: String): String {
        val number = value.toDoubleOrNull()
        return when {
            number != null -> number.toString()
            else -> value.replace("[", "").replace("]", "")
        }
    }

    @Test
    fun ac12EveryOptionReadsBackAfterInit() {
        val runtime = runtime()
        assertTrue(runtime.mpvVersion.contains(MpvOptions.PINNED_MPV), "options are pinned to ${MpvOptions.PINNED_MPV}")
        val caFile = "/etc/ssl/cert.pem"
        val expected = MpvOptions.all(MpvOptions.Profile.Test, userAgent = "Telvy/Test", caFile = caFile)
        val handle = MpvHandle(runtime.lib, MpvOptions.Profile.Test, "Telvy/Test", caFile) {}
        try {
            val mismatches = expected.mapNotNull { (name, value) ->
                val actual = handle.getString("options/$name")
                val same = actual != null && normalize(actual) == normalize(value)
                if (same) null else "$name: expected '$value', was '$actual'"
            }
            assertEquals(emptyList(), mismatches)
            // §3.2 rows checked explicitly (AC-12/AC-21): https-only whitelist without http/file/data, no headers.
            assertEquals("protocol_whitelist=https,tls,tcp,crypto,hls", handle.getString("options/demuxer-lavf-o"))
            assertEquals("", handle.getString("options/http-header-fields"))
            assertEquals("yes", handle.getString("options/tls-verify"))
            assertEquals("no", handle.getString("options/load-unsafe-playlists"))
        } finally {
            handle.destroy()
        }
    }

    @Test
    fun ac12ScriptOptionsDoNotExistInOurBuild() {
        val lib = runtime().lib
        CLocale.ensureNumericC()
        val ctx = requireNotNull(lib.mpv_create())
        try {
            for (name in MpvOptions.ABSENT_SCRIPT_OPTIONS) {
                assertEquals(OPTION_NOT_FOUND, lib.mpv_set_option_string(ctx, name, "no"), name)
            }
        } finally {
            lib.mpv_terminate_destroy(ctx)
        }
    }

    @Test
    fun ac12ConfigAndScriptsFromUserDirsAreNotRead() {
        runtime()
        val home = Files.createTempDirectory("mpvhome").toFile()
        val marker = File(home, "script-ran")
        val luaPath = marker.absolutePath.replace("\\", "/")
        for (dir in listOf(File(home, "mpv"), File(home, ".config/mpv"), File(home, ".mpv"), File(home, "xdg/mpv"))) {
            File(dir, "scripts").mkdirs()
            File(dir, "mpv.conf").writeText("volume=37\nscreenshot-directory=${home.absolutePath}\n")
            File(dir, "scripts/x.lua").writeText("io.open('$luaPath', 'w'):close()\n")
        }
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val process = ProcessBuilder(
            java,
            "-cp",
            System.getProperty("java.class.path"),
            "-Dtelvy.mpv.nativesDir=${System.getProperty("telvy.mpv.nativesDir")}",
            ConfigIsolationMain::class.java.name,
        ).apply {
            environment()["HOME"] = home.absolutePath
            environment()["MPV_HOME"] = File(home, "mpv").absolutePath
            environment()["XDG_CONFIG_HOME"] = File(home, "xdg").absolutePath
            redirectErrorStream(true)
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(TIMEOUT_S, TimeUnit.SECONDS))
        assertTrue(output.contains("volume=100.000000"), output)
        assertTrue(
            output.contains("screenshot-directory=\n") || output.trimEnd().endsWith("screenshot-directory="),
            output
        )
        assertTrue(!marker.exists(), "a user script was executed")
    }

    private companion object {
        const val OPTION_NOT_FOUND = -5
        const val TIMEOUT_S = 60L
    }
}

/** Child process for [MpvOptionsTest.ac12ConfigAndScriptsFromUserDirsAreNotRead] (its own environment). */
object ConfigIsolationMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val runtime = (MpvRuntime.load() as MpvLoadResult.Loaded).runtime
        val handle = MpvHandle(runtime.lib, MpvOptions.Profile.Test, "Telvy/Test") {}
        println("volume=${handle.getString("volume")}")
        println("screenshot-directory=${handle.getString("options/screenshot-directory")}")
        handle.destroy()
    }
}
