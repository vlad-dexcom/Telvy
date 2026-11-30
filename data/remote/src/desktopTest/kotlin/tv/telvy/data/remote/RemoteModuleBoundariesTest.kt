package tv.telvy.data.remote

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteModuleBoundariesTest {
    private val mainSources = listOf("commonMain", "jvmCommonMain", "androidMain", "desktopMain")
        .map { File("src/$it") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }

    /** AC-23: remote code cannot reach accounts, settings writes or the updater. */
    @Test
    fun ac23MainCodeDoesNotReferenceAccountSettingsOrUpdaterApis() {
        assertTrue(mainSources.size > 10, "found ${mainSources.size} files")
        val forbidden = listOf(
            "AuthRepository",
            "switchTo",
            "switchToGuest",
            "signIn",
            "signOut",
            "settings.edit",
            ".edit {",
            "settings.set(",
            "settings.reset(",
            "tv.telvy.data.auth",
            "tv.telvy.data.updater",
            "UpdateService",
        )
        mainSources.forEach { file ->
            val text = file.readText()
            forbidden.forEach { assertFalse(it in text, "${file.name} references $it") }
        }
        val script = File("build.gradle.kts").readText()
        listOf("projects.data.auth", "projects.data.authApi", "projects.data.updater", "projects.data.updaterApi")
            .forEach { assertFalse(it in script, "data/remote must not depend on $it") }
        val api = File("../remote-api/build.gradle.kts").readText()
        listOf("projects.data.auth", "projects.data.updater").forEach { assertFalse(it in api) }
    }

    /** §3.10: production code never opts into the loopback test entry points. */
    @Test
    fun loopbackIsOnlySelectableByTests() {
        mainSources.filter { it.name != "LanInterfaces.kt" && it.name != "LanSockets.kt" }.forEach { file ->
            assertFalse("LoopbackForTestsOnly" in file.readText(), file.name)
        }
    }
}
