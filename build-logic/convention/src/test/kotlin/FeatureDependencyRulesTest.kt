import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** features-public AC-1: dependency rule of :feature:* modules on fixtures. */
class FeatureDependencyRulesTest {
    @Test
    fun ac1AllowedMainAndTestDependenciesPass() {
        val auth = mapOf(
            "commonMainImplementation" to listOf(":data:auth-api", ":core:common", ":core:designsystem"),
            "commonMainApi" to listOf(":core:resources"),
            "jvmCommonMainImplementation" to listOf(":core:ui"),
            "desktopMainImplementation" to listOf(":player:api", ":data:youtube-api"),
            "commonTestImplementation" to listOf(":core:testing", ":data:youtube-testing"),
            "desktopTestImplementation" to listOf(":player:testing"),
            "androidHostTestImplementation" to listOf(":core:testing"),
        )
        assertEquals(emptyList(), FeatureDependencyRules.violations(":feature:auth", auth))
    }

    @Test
    fun ac1ImplementationsAndFeaturesFailInMain() {
        val deps = mapOf(
            "commonMainImplementation" to listOf(":data:auth", ":feature:home", ":core:ui"),
            "androidMainImplementation" to listOf(":player:media3"),
            "desktopMainApi" to listOf(":player:mpv", ":data:youtube-newpipe"),
            "jvmCommonMainCompileOnly" to listOf(":app:shared"),
            "commonMainRuntimeOnly" to listOf(":tools:detekt-rules"),
        )
        assertEquals(
            listOf(
                "androidMainImplementation -> :player:media3",
                "commonMainImplementation -> :data:auth",
                "commonMainImplementation -> :feature:home",
                "commonMainRuntimeOnly -> :tools:detekt-rules",
                "desktopMainApi -> :data:youtube-newpipe",
                "desktopMainApi -> :player:mpv",
                "jvmCommonMainCompileOnly -> :app:shared",
            ),
            FeatureDependencyRules.violations(":feature:video", deps),
        )
    }

    @Test
    fun ac1TestsMayOnlyAddTestingModules() {
        val deps = mapOf(
            "commonTestImplementation" to listOf(":core:testing", ":data:youtube-newpipe"),
            "desktopTestImplementation" to listOf(":core:database", ":player:testing"),
            "androidHostTestImplementation" to listOf(":data:auth"),
            "testImplementation" to listOf(":player:media3"),
        )
        assertEquals(
            listOf(
                "androidHostTestImplementation -> :data:auth",
                "commonTestImplementation -> :data:youtube-newpipe",
                "desktopTestImplementation -> :core:database",
                "testImplementation -> :player:media3",
            ),
            FeatureDependencyRules.violations(":feature:search", deps),
        )
    }

    @Test
    fun ac1OnlyDependencyBucketsAreChecked() {
        assertFalse(FeatureDependencyRules.isChecked("detektPlugins"))
        assertFalse(FeatureDependencyRules.isChecked("desktopCompileClasspath"))
        assertFalse(FeatureDependencyRules.isChecked("kover"))
        assertTrue(FeatureDependencyRules.isChecked("commonMainImplementation"))
        assertEquals(
            emptyList(),
            FeatureDependencyRules.violations(":feature:home", mapOf("detektPlugins" to listOf(":tools:detekt-rules"))),
        )
    }

    @Test
    fun ac1PathRules() {
        listOf(":core:ui", ":core:common", ":data:youtube-api", ":data:auth-api", ":player:api").forEach {
            assertTrue(FeatureDependencyRules.isAllowedInMain(it), it)
        }
        listOf(":data:auth", ":data:apix", ":player:testing", ":feature:auth", ":core", ":core:a:b", "core:ui").forEach {
            assertFalse(FeatureDependencyRules.isAllowedInMain(it), it)
        }
    }

    /** third-party AC-32: :feature:video may use the third-party contracts, and its tests the third-party fakes. */
    @Test
    fun thirdPartyAc32ApiInMainAndTestingInTestsPass() {
        val deps = mapOf(
            "commonMainImplementation" to listOf(":data:thirdparty-api"),
            "commonTestImplementation" to listOf(":data:thirdparty-testing"),
        )
        assertEquals(emptyList(), FeatureDependencyRules.violations(":feature:video", deps))
        assertEquals(
            listOf("commonMainImplementation -> :data:sponsorblock", "commonMainImplementation -> :data:thirdparty-testing"),
            FeatureDependencyRules.violations(
                ":feature:video",
                mapOf("commonMainImplementation" to listOf(":data:sponsorblock", ":data:thirdparty-testing")),
            ),
        )
    }
}
