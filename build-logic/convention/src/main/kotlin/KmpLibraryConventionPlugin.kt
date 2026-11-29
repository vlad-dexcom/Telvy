import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Kotlin Multiplatform library with Android and Desktop (JVM) targets.
 *
 * Source sets: `commonMain` → `jvmCommonMain` (JVM code shared by Android and Desktop) → `androidMain` / `desktopMain`,
 * and the same shape for tests (`jvmCommonTest` → `androidHostTest` / `desktopTest`).
 */
class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = target.configureTelvyKmp(withDesktop = true)
}
