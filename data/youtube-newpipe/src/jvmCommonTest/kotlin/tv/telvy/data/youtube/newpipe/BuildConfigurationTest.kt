package tv.telvy.data.youtube.newpipe

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AC-37 (static part): JitPack only via exclusiveContent, NewPipe artifacts verified, dev tasks outside `check`. */
class BuildConfigurationTest {
    private val root = File("../..")

    @Test
    fun ac37JitPackIsDeclaredOnceInsideExclusiveContent() {
        val settings = File(root, "settings.gradle.kts").readText()
        assertEquals(1, Regex("jitpack\\.io").findAll(settings).count())
        val block = settings.substringAfter("exclusiveContent {").substringBefore("\n        }\n")
        assertTrue(
            "jitpack.io" in block && "includeGroupByRegex(\"com\\\\.github\\\\.TeamNewPipe(\\\\..*)?\")" in block,
            block
        )
        root.walkTopDown()
            .filter { it.name.endsWith(".gradle.kts") && "/build/" !in it.path && "/.gradle/" !in it.path }
            .filter { it.canonicalPath != File(root, "settings.gradle.kts").canonicalPath }
            .forEach { assertFalse("jitpack" in it.readText().lowercase(), "${it.path} declares JitPack") }
    }

    @Test
    fun ac37NewArtifactsAreInTheVerificationMetadata() {
        val metadata = File(root, "gradle/verification-metadata.xml").readText()
        listOf(
            """group="com.github.TeamNewPipe" name="NewPipeExtractor" version="v0.27.1"""",
            """group="com.github.TeamNewPipe" name="nanojson"""",
            """group="org.mozilla" name="rhino" version="1.8.1"""",
            """group="org.jsoup" name="jsoup"""",
            """group="com.google.protobuf" name="protobuf-javalite"""",
            """group="com.android.tools" name="desugar_jdk_libs_nio"""",
        ).forEach { assertTrue(it in metadata, "missing $it") }
        assertFalse("""name="rhino-engine"""" in metadata)
    }

    @Test
    fun ac37FixtureRecordingAndLiveSmokeTestAreNotPartOfCheck() {
        val build = File("build.gradle.kts").readText()
        assertTrue("tasks.register<Test>(\"recordFixtures\")" in build)
        assertTrue("tasks.register<Test>(\"liveSmokeTest\")" in build)
        assertFalse(
            Regex("""(check|prePr|test)[^\n]*dependsOn[^\n]*(recordFixtures|liveSmokeTest)""").containsMatchIn(build)
        )
        val rootBuild = File(root, "build.gradle.kts").readText()
        assertFalse("recordFixtures" in rootBuild || "liveSmokeTest" in rootBuild)
    }
}
