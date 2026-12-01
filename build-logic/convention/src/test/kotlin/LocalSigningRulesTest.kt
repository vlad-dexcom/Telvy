import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** tv-performance AC-2: benchmarkRelease is signed with an external key or the debug key, never a repository file. */
class LocalSigningRulesTest {
    private val repo = Files.createTempDirectory("repo").toFile()
    private val outside = Files.createTempDirectory("keys").toFile()
    private val keystore = File(outside, "telvy.jks").apply { writeText("not a real keystore") }
    private val complete = mapOf(
        "telvy.signing.storeFile" to keystore.path,
        "telvy.signing.storePassword" to "store-pass",
        "telvy.signing.keyAlias" to "telvy",
        "telvy.signing.keyPassword" to "key-pass",
    )

    @Test
    fun tvPerformanceAc2NothingConfiguredUsesTheDebugKey() {
        assertEquals(LocalSigningRules.Result.DebugKey, LocalSigningRules.resolve(emptyMap(), emptyMap(), repo))
        val blank = complete.mapValues { " " }
        assertEquals(LocalSigningRules.Result.DebugKey, LocalSigningRules.resolve(blank, emptyMap(), repo))
    }

    @Test
    fun tvPerformanceAc2ExternalKeyFromLocalPropertiesOrEnvironment() {
        val fromProperties = assertIs<LocalSigningRules.Result.ExternalKey>(
            LocalSigningRules.resolve(complete, emptyMap(), repo),
        )
        assertEquals(keystore.canonicalFile, fromProperties.storeFile)
        assertEquals("telvy", fromProperties.keyAlias)
        val env = complete.mapKeys { LocalSigningRules.envName(it.key) } + ("TELVY_SIGNING_KEY_ALIAS" to "from-env")
        val fromEnv = assertIs<LocalSigningRules.Result.ExternalKey>(
            LocalSigningRules.resolve(complete, env, repo),
        )
        assertEquals("from-env", fromEnv.keyAlias)
        assertEquals("TELVY_SIGNING_STORE_FILE", LocalSigningRules.envName("telvy.signing.storeFile"))
        // Passwords never appear in the rendered value (Gradle may log it).
        assertTrue("pass" !in fromProperties.toString())
    }

    @Test
    fun tvPerformanceAc2MisconfigurationFailsInsteadOfFallingBack() {
        val partial = complete - "telvy.signing.keyPassword"
        assertIs<LocalSigningRules.Result.Error>(LocalSigningRules.resolve(partial, emptyMap(), repo))
        val missingFile = complete + ("telvy.signing.storeFile" to File(outside, "absent.jks").path)
        assertIs<LocalSigningRules.Result.Error>(LocalSigningRules.resolve(missingFile, emptyMap(), repo))
    }

    @Test
    fun tvPerformanceAc2KeystoreInsideTheRepositoryIsRejected() {
        File(repo, "keys").mkdirs()
        File(repo, "keys/telvy.jks").writeText("x")
        val absolute = complete + ("telvy.signing.storeFile" to File(repo, "keys/telvy.jks").path)
        assertIs<LocalSigningRules.Result.Error>(LocalSigningRules.resolve(absolute, emptyMap(), repo))
        val relative = complete + ("telvy.signing.storeFile" to "keys/telvy.jks")
        assertIs<LocalSigningRules.Result.Error>(LocalSigningRules.resolve(relative, emptyMap(), repo))
        val escaping = complete + ("telvy.signing.storeFile" to File(repo, "keys/../keys/telvy.jks").path)
        assertIs<LocalSigningRules.Result.Error>(LocalSigningRules.resolve(escaping, emptyMap(), repo))
    }

    @Test
    fun tvPerformanceAc2ParsesLocalProperties() {
        assertEquals(emptyMap(), LocalSigningRules.parseProperties(null))
        assertEquals(
            mapOf("sdk.dir" to "/sdk", "telvy.signing.keyAlias" to "a"),
            LocalSigningRules.parseProperties("sdk.dir=/sdk\ntelvy.signing.keyAlias=a\n"),
        )
    }
}
