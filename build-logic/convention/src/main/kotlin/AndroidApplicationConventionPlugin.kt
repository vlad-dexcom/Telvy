import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android application (TV + mobile in one APK) using AGP built-in Kotlin.
 * Flavors: `full` (tv.telvy) and `foss` (tv.telvy.foss).
 *
 * Security checks (all part of `prePr`): `check<Variant>ManifestSecurity` for every variant, `checkFossDependencies`
 * and `checkNetworkSecurityConfig`.
 */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("telvy.compose")
        pluginManager.apply("telvy.detekt")
        pluginManager.apply("telvy.kover")

        extensions.configure<ApplicationExtension> {
            namespace = "tv.telvy"
            compileSdk = libs.intVersion("android-compileSdk")
            defaultConfig {
                applicationId = "tv.telvy"
                minSdk = libs.intVersion("android-minSdk")
                targetSdk = libs.intVersion("android-targetSdk")
            }
            // NewPipeExtractor (via :data:youtube-newpipe) uses java.nio.file APIs that need desugaring below API 26/33.
            compileOptions { isCoreLibraryDesugaringEnabled = true }
            flavorDimensions += "distribution"
            productFlavors {
                create("full") { dimension = "distribution" }
                create("foss") {
                    dimension = "distribution"
                    applicationIdSuffix = ".foss"
                }
            }
            buildTypes {
                getByName("release") {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    isDebuggable = false
                    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                }
            }
            buildFeatures {
                compose = true
                buildConfig = false
            }
            lint {
                warningsAsErrors = true
                abortOnError = true
                checkDependencies = true
                error += "NewApi"
                // New dependency versions are handled by Dependabot, not by lint.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                // AndroidX libraries may ship lint checks built for a different lint API; not actionable here.
                disable += "ObsoleteLintCustomCheck"
            }
        }
        dependencies { add("coreLibraryDesugaring", libs.library("desugar-jdk-libs-nio")) }
        extensions.configure<KotlinAndroidProjectExtension> {
            jvmToolchain(libs.intVersion("jvmToolchain"))
        }
        configureKotlinCompiler()
        registerSecurityChecks()
    }

    private fun Project.registerSecurityChecks() {
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                val name = variant.name.replaceFirstChar { it.uppercase() }
                tasks.register<ManifestSecurityCheckTask>("check${name}ManifestSecurity") {
                    group = "verification"
                    description = "Checks the merged manifest of ${variant.name} against the security rules."
                    mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                    applicationId.set(variant.applicationId)
                    expectedApplicationId.set(EXPECTED_APPLICATION_IDS.getValue(variant.flavorName.orEmpty()))
                    releaseBuild.set(variant.buildType == "release")
                    report.set(layout.buildDirectory.file("reports/security/${variant.name}-manifest.txt"))
                }
            }
        }
        tasks.register<FossDependenciesCheckTask>("checkFossDependencies") {
            group = "verification"
            description = "Fails if fossReleaseRuntimeClasspath contains Google/Firebase proprietary artifacts."
            rootComponent.set(
                configurations.named("fossReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent },
            )
        }
        tasks.register<NetworkSecurityConfigCheckTask>("checkNetworkSecurityConfig") {
            group = "verification"
            description = "Checks that network_security_config.xml exists only in src/main and is HTTPS-only."
            val src = layout.projectDirectory.dir("src")
            sourceRoot.set(src)
            configFiles.from(src.asFileTree.matching { include("**/${NetworkSecurityConfigRules.FILE_NAME}") })
            report.set(layout.buildDirectory.file("reports/security/network-security-config.txt"))
        }
    }

    private companion object {
        val EXPECTED_APPLICATION_IDS = mapOf("full" to "tv.telvy", "foss" to "tv.telvy.foss")
    }
}
