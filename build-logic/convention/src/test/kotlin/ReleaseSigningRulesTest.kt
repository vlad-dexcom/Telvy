import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** packaging AC-2/AC-3/AC-4: release keystore configuration and the build types that may use it. */
class ReleaseSigningRulesTest {
    private val repo = Files.createTempDirectory("repo").toFile()
    private val outside = Files.createTempDirectory("keys").toFile()
    private val keystore = File(outside, "release.jks").apply { writeText("not a real keystore") }
    private val storePassword = "SENTINEL-STORE-PASSWORD-1f3a"
    private val keyPassword = "SENTINEL-KEY-PASSWORD-9c7e"
    private val complete = mapOf(
        "telvy.release.storeFile" to keystore.path,
        "telvy.release.storePassword" to storePassword,
        "telvy.release.keyAlias" to "telvy",
        "telvy.release.keyPassword" to keyPassword,
    )

    private fun assertNoSecrets(text: String) {
        assertFalse(text.contains(storePassword), text)
        assertFalse(text.contains(keyPassword), text)
    }

    @Test
    fun packagingAc3NothingSetLeavesReleaseUnsigned() {
        assertEquals(ReleaseSigningRules.Result.Unsigned, ReleaseSigningRules.resolve(emptyMap(), emptyMap(), repo))
        val blank = complete.mapValues { " " }
        assertEquals(ReleaseSigningRules.Result.Unsigned, ReleaseSigningRules.resolve(blank, emptyMap(), repo))
    }

    @Test
    fun packagingAc3AllSetConfiguresAndEnvironmentWinsPerKey() {
        val fromProperties = assertIs<ReleaseSigningRules.Result.Configured>(
            ReleaseSigningRules.resolve(complete, emptyMap(), repo),
        )
        assertEquals(keystore.canonicalFile, fromProperties.storeFile)
        assertEquals(storePassword, fromProperties.storePassword)
        assertEquals("telvy", fromProperties.keyAlias)
        assertEquals(keyPassword, fromProperties.keyPassword)
        assertNoSecrets(fromProperties.toString())
        val env = mapOf("TELVY_RELEASE_KEY_ALIAS" to "from-env")
        val mixed = assertIs<ReleaseSigningRules.Result.Configured>(ReleaseSigningRules.resolve(complete, env, repo))
        assertEquals("from-env", mixed.keyAlias)
        assertEquals(storePassword, mixed.storePassword)
        val onlyEnv = complete.mapKeys { ReleaseSigningRules.envName(it.key) }
        assertIs<ReleaseSigningRules.Result.Configured>(ReleaseSigningRules.resolve(emptyMap(), onlyEnv, repo))
        assertEquals("TELVY_RELEASE_STORE_PASSWORD", ReleaseSigningRules.envName("telvy.release.storePassword"))
    }

    @Test
    fun packagingAc3PartialConfigurationNamesTheMissingKeysOnly() {
        for (count in 1..3) {
            val subsets = complete.keys.toList().let { keys -> keys.indices.map { keys.drop(it).take(count) } }
            subsets.filter { it.size == count }.forEach { present ->
                val error = assertIs<ReleaseSigningRules.Result.Error>(
                    ReleaseSigningRules.resolve(complete.filterKeys { it in present }, emptyMap(), repo),
                )
                (complete.keys - present.toSet()).forEach { assertTrue(error.message.contains(it), error.message) }
                assertNoSecrets(error.message)
            }
        }
    }

    @Test
    fun packagingAc3KeystoreInsideTheRepositoryOrNotAFileIsRejected() {
        val inside = File(repo, "release.jks").apply { writeText("x") }
        listOf(inside.path, "release.jks", File(outside, "missing.jks").path, outside.path).forEach { path ->
            val error = assertIs<ReleaseSigningRules.Result.Error>(
                ReleaseSigningRules.resolve(complete + ("telvy.release.storeFile" to path), emptyMap(), repo),
            )
            assertTrue(error.message.contains("telvy.release.storeFile"), error.message)
            assertNoSecrets(error.message)
        }
    }

    private fun androidProject(): Pair<org.gradle.api.Project, ApplicationExtension> {
        val project = ProjectBuilder.builder().withProjectDir(Files.createTempDirectory("app").toFile()).build()
        project.pluginManager.apply("com.android.application")
        val android = project.extensions.getByType(ApplicationExtension::class.java)
        android.buildTypes.create("benchmarkRelease") { initWith(android.buildTypes.getByName("release")) }
        android.buildTypes.create("nonMinifiedRelease") { initWith(android.buildTypes.getByName("release")) }
        return project to android
    }

    @Test
    fun packagingAc4OnlyTheReleaseBuildTypeGetsTheReleaseKeystore() {
        val (_, android) = androidProject()
        val configured = assertIs<ReleaseSigningRules.Result.Configured>(
            ReleaseSigningRules.resolve(complete, emptyMap(), repo),
        )
        android.configureReleaseSigning(configured)
        // A build type declared later must not pick it up either.
        android.buildTypes.create("lateBuildType")
        val release = assertNotNull(android.buildTypes.getByName("release").signingConfig)
        assertEquals(RELEASE_SIGNING_CONFIG, release.name)
        assertEquals(keystore.canonicalFile, release.storeFile)
        android.buildTypes.filter { it.name != "release" }.forEach { buildType ->
            assertTrue(buildType.signingConfig?.name != RELEASE_SIGNING_CONFIG, buildType.name)
        }
        assertEquals(
            setOf("benchmarkRelease", "debug", "lateBuildType", "nonMinifiedRelease", "release"),
            android.buildTypes.names,
        )
    }

    @Test
    fun packagingAc3UnsignedLeavesReleaseWithoutSigningAndErrorsFailConfiguration() {
        val (_, android) = androidProject()
        android.configureReleaseSigning(ReleaseSigningRules.Result.Unsigned)
        assertNull(android.buildTypes.getByName("release").signingConfig)
        assertFailsWith<GradleException> {
            android.configureReleaseSigning(ReleaseSigningRules.Result.Error("Release signing is partially configured"))
        }
    }

    @Test
    fun packagingAc2VersionComesFromTheGradleProperty() {
        val dir = Files.createTempDirectory("versioned").toFile()
        File(dir, "gradle.properties").writeText("telvy.version=1.2.3\n")
        val project = ProjectBuilder.builder().withProjectDir(dir).build()
        assertEquals(TelvyVersion.parse("1.2.3"), project.telvyVersion())
        val bad = Files.createTempDirectory("bad").toFile()
        File(bad, "gradle.properties").writeText("telvy.version=1.2\n")
        assertFailsWith<GradleException> { ProjectBuilder.builder().withProjectDir(bad).build().telvyVersion() }
        val missing = ProjectBuilder.builder().withProjectDir(Files.createTempDirectory("none").toFile()).build()
        assertFailsWith<GradleException> { missing.telvyVersion() }
    }

    @Test
    fun packagingAc2RepositoryVersionIsValid() {
        val properties = LocalSigningRules.parseProperties(File("../../gradle.properties").readText())
        val version = TelvyVersion.parse(properties.getValue(TelvyVersion.PROPERTY))
        assertEquals("0.1.0", version.versionName)
        assertEquals(100, version.versionCode)
    }
}
