package tv.telvy.data.youtube.innertube

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Static parts of AC-1, AC-2 and AC-33; the resolved-graph part of AC-1 is `verifyYouTubeApiIsolation` in `check`. */
class BuildConfigurationTest {
    private val root = File("../..")

    @Test
    fun ac1ApiGainsOnlyTheSpecTypesAndTheImplementationKeepsItsBoundaries() {
        val apiSources = File(root, "data/youtube-api/src/commonMain/kotlin/tv/telvy/data/youtube/api").list().orEmpty()
        // PlaybackHistory.kt: the playback-history contract added by library §3.1 (pure Kotlin, no new dependency).
        // ContinueWatching.kt: the Continue watching contract added by continue-watching §3.1.
        // StreamDeobfuscator.kt: the n/sig deobfuscation contract added by signed-in-streams §3.1.
        assertEquals(
            setOf(
                "AuthenticatedYouTube.kt",
                "ContinueWatching.kt",
                "PlaybackHistory.kt",
                "PoToken.kt",
                "StreamDeobfuscator.kt",
                "YouTubeSource.kt",
            ),
            apiSources.toSet(),
        )
        val apiBuild = File(root, "data/youtube-api/build.gradle.kts").readText()
        assertEquals(
            listOf("projects.core.common", "projects.core.model"),
            Regex("""api\((projects\.[a-zA-Z.]+)\)""").findAll(apiBuild).map { it.groupValues[1] }.toList(),
        )
        assertFalse("ktor" in apiBuild || "projects.data" in apiBuild)
        val build = File("build.gradle.kts").readText()
        listOf("projects.data.youtubeNewpipe", "projects.core.database", "projects.core.settings").forEach {
            assertFalse(it in build, "innertube must not depend on $it")
        }
        val isolation = File(root, "build-logic/convention/src/main/kotlin/YouTubeApiIsolation.kt").readText()
        listOf(":data:youtube-newpipe", ":core:database", ":core:settings", ":data:auth'", "io\\\\.ktor:").forEach {
            assertTrue(it in isolation, "isolation check misses $it")
        }
        assertTrue("path.startsWith(\":feature:\")" in isolation && "dependsOn(task)" in isolation)
        assertTrue("path.startsWith(\":feature:\") -> newPipeArtifacts + implementations" in isolation)
    }

    @Test
    fun ac2AuthRequiredWithThreeReasons() {
        assertEquals(
            listOf("NotSignedIn", "ReauthRequired", "SecureStorageUnavailable"),
            AuthRequiredReason.entries.map { it.name },
        )
        val error: AppError = AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "m")
        assertEquals("m", error.message)
        val spec = File(root, "docs/specs/core-modules.md").readText()
        assertTrue("public data class AuthRequired(val reason: AuthRequiredReason" in spec)
    }

    @Test
    fun ac33DeveloperTasksAreNotPartOfCheck() {
        val build = File("build.gradle.kts").readText()
        assertTrue("tasks.register<Test>(\"recordFixtures\")" in build)
        assertTrue("tasks.register<Test>(\"liveSmokeTest\")" in build)
        assertFalse(
            Regex("""(check|prePr|test)[^\n]*dependsOn[^\n]*(recordFixtures|liveSmokeTest)""").containsMatchIn(build)
        )
        val rootBuild = File(root, "build.gradle.kts").readText()
        assertFalse("recordFixtures" in rootBuild || "liveSmokeTest" in rootBuild)
        // Only catalog libraries that were already resolved elsewhere (no new artifacts to verify).
        val libs = Regex("""libs\.([a-z.]+)""").findAll(build).map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                "kotlinx.serialization.json",
                "ktor.client.logging",
                "ktor.client.mock",
                "kotlinx.coroutines.test",
                "turbine",
                "plugins.telvy.kmp.library",
                "plugins.kotlin.serialization",
            ),
            libs,
        )
    }
}
