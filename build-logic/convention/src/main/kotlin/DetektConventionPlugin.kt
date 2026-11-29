import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.gradle.language.base.plugins.LifecycleBasePlugin

private const val DETEKT_RULES_PROJECT = ":tools:detekt-rules"

/** detekt + ktlint (detekt-formatting) + `telvy-security` rules with the shared config in `config/detekt/detekt.yml`. */
class DetektConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("io.gitlab.arturbosch.detekt")

        extensions.configure<DetektExtension> {
            buildUponDefaultConfig = true
            config.setFrom(rootProject.file("config/detekt/detekt.yml"))
            parallel = true
            source.setFrom(
                fileTree(projectDir) {
                    include("src/**/*.kt", "*.kts")
                    exclude("build/**")
                },
            )
        }
        dependencies {
            add("detektPlugins", libs.library("detekt-formatting"))
            // Custom rule set `telvy-security`; the rule module itself is linted without it (no circular dependency).
            if (path != DETEKT_RULES_PROJECT) {
                add("detektPlugins", project(DETEKT_RULES_PROJECT))
            }
        }
        // detekt 1.23.x embeds the Kotlin compiler it was built with; keep KGP from upgrading it.
        configurations.matching { it.name == "detekt" }.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == "org.jetbrains.kotlin") {
                    useVersion(libs.version("detekt-kotlin"))
                }
            }
        }
        tasks.withType<Detekt>().configureEach {
            jvmTarget = libs.version("jvmToolchain")
            // Per-source-set tasks take their sources from the compilation, including generated code
            // (Compose resources, SQLDelight); only hand-written code is analysed.
            exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }
            reports {
                html.required.set(true)
                sarif.required.set(true)
                xml.required.set(false)
                txt.required.set(false)
                md.required.set(false)
            }
        }
        // The plain `detekt` task (in `check` by default) has no type resolution, so rules that need it are silently
        // skipped. Gate `check` on every per-source-set task too (commonMain/jvmCommonMain via metadata, and the
        // androidMain/desktopMain/main and test compilations with type resolution).
        plugins.withType<LifecycleBasePlugin> {
            tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) {
                dependsOn(tasks.withType<Detekt>().matching { it.name != "detekt" && !it.name.endsWith("Dev") })
            }
        }
        Unit
    }
}
