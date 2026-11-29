import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `registerTelvyModuleChecks()` is called by `configureTelvyKmp()`, which both `telvy.kmp.library` and
 * `telvy.kmp.android` use, so a `:feature:*` module gets the features-public dependency check and the youtube-newpipe
 * isolation check whichever convention it applies — also without the Desktop target (Android-only configurations).
 */
class TelvyModuleChecksTest {
    private fun project(vararg path: String, desktop: Boolean): Project {
        var project = ProjectBuilder.builder().build()
        path.forEach { project = ProjectBuilder.builder().withName(it).withParent(project).build() }
        project.pluginManager.apply("base")
        val android = listOf("androidCompileClasspath", "androidRuntimeClasspath", "androidHostTestRuntimeClasspath")
        val desktopNames = listOf("desktopCompileClasspath", "desktopRuntimeClasspath", "desktopTestRuntimeClasspath")
        (android + if (desktop) desktopNames else emptyList()).forEach { project.configurations.create(it) }
        return project
    }

    private fun Project.checkDependencies(): Set<String> =
        tasks.getByName("check").taskDependencies.getDependencies(null).map { it.name }.toSet()

    @Test
    fun featureModulesGetBothChecksWithEitherTargetSet() {
        listOf(true, false).forEach { desktop ->
            val feature = project("feature", "search", desktop = desktop)
            feature.registerTelvyModuleChecks()
            assertNotNull(feature.tasks.findByName("verifyFeatureDependencies"), "desktop=$desktop")
            assertNotNull(feature.tasks.findByName("verifyYouTubeApiIsolation"), "desktop=$desktop")
            assertTrue(
                feature.checkDependencies().containsAll(setOf("verifyFeatureDependencies", "verifyYouTubeApiIsolation")),
                "desktop=$desktop",
            )
        }
    }

    @Test
    fun youTubeApiModulesGetOnlyTheIsolationCheck() {
        val api = project("data", "youtube-api", desktop = true)
        api.registerTelvyModuleChecks()
        assertNotNull(api.tasks.findByName("verifyYouTubeApiIsolation"))
        assertNull(api.tasks.findByName("verifyFeatureDependencies"))
    }

    @Test
    fun otherModulesGetNeither() {
        val engine = project("player", "media3", desktop = false)
        engine.registerTelvyModuleChecks()
        assertEquals(
            emptyList(),
            listOf("verifyFeatureDependencies", "verifyYouTubeApiIsolation").mapNotNull { engine.tasks.findByName(it) },
        )
    }
}
