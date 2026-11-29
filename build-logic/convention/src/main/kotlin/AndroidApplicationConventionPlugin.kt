import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.gms.googleservices.GoogleServicesPlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

/**
 * Android application (TV + mobile in one APK) using AGP built-in Kotlin.
 * Flavors: `full` (tv.telvy) and `foss` (tv.telvy.foss).
 *
 * Security checks (all part of `prePr`): `check<Variant>ManifestSecurity` for every variant, `checkFossDependencies`,
 * `checkNetworkSecurityConfig`, `check{FossDebug,FossRelease}NoGoogleServices`, `checkFullDependencies` and
 * `checkNoFirebaseConfigCommitted`.
 *
 * Firebase (crash-reporting §3.5): the Google-services and Crashlytics plugins are applied only if
 * `src/full/google-services.json` exists, which is never committed.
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
        configureFirebase()
        registerSecurityChecks()
    }

    /**
     * Applies the Firebase Gradle plugins only with a (git-ignored) `src/full/google-services.json`. The file's
     * existence is read through a provider, so it is a configuration-cache input.
     */
    private fun Project.configureFirebase() {
        val config = layout.projectDirectory.file(GOOGLE_SERVICES_JSON)
        val configured = providers.fileContents(config).asBytes.isPresent
        if (!configured) return
        pluginManager.apply("com.google.gms.google-services")
        pluginManager.apply("com.google.firebase.crashlytics")
        extensions.configure<GoogleServicesPlugin.GoogleServicesPluginConfig> {
            // foss variants have no JSON (it lives in src/full only) and must still build.
            missingGoogleServicesStrategy = GoogleServicesPlugin.MissingGoogleServicesStrategy.IGNORE
        }
        // prePr never uploads: only packaging opts in with -Ptelvy.crashlytics.uploadMapping=true.
        val uploadMapping = providers.gradleProperty(UPLOAD_MAPPING_PROPERTY).orNull == "true"
        extensions.configure<ApplicationExtension> {
            buildTypes.configureEach {
                (this as ExtensionAware).extensions.configure<CrashlyticsExtension>("firebaseCrashlytics") {
                    mappingFileUploadEnabled = uploadMapping
                }
            }
        }
        tasks.configureEach {
            val fossTask = FOSS_VARIANTS.any { FossArtifactRules.isFirebaseTaskOf(it, name) }
            val upload = name.startsWith("uploadCrashlytics")
            if (fossTask || (upload && !uploadMapping)) enabled = false
        }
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
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants(selector().withFlavor("distribution" to "foss")) { variant ->
                val name = variant.name.replaceFirstChar { it.uppercase() }
                tasks.register<FossNoGoogleServicesCheckTask>("check${name}NoGoogleServices") {
                    group = "verification"
                    description = "Fails if ${variant.name} has a Firebase/GMS manifest entry, resource or enabled task."
                    variantName.set(variant.name)
                    mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                    symbolList.set(variant.artifacts.get(SingleArtifact.RUNTIME_SYMBOL_LIST))
                    // Evaluated after configuration, when the Firebase plugins (if applied) have registered theirs.
                    enabledFirebaseTasks.set(
                        provider {
                            tasks.names.filter { FossArtifactRules.isFirebaseTaskOf(variant.name, it) }
                                .filter { tasks.named(it).get().enabled }
                        },
                    )
                    report.set(layout.buildDirectory.file("reports/security/${variant.name}-google-services.txt"))
                }
            }
        }
        tasks.register<FossDependenciesCheckTask>("checkFossDependencies") {
            group = "verification"
            description = "Fails if any foss configuration contains Google/Firebase proprietary artifacts."
            val available = FossDependencyRules.Configurations.mapNotNull { configurations.findByName(it) }
            available.forEach { rootComponents.put(it.name, it.incoming.resolutionResult.rootComponent) }
            availableConfigurations.set(available.map { it.name })
        }
        tasks.register<FullDependenciesCheckTask>("checkFullDependencies") {
            group = "verification"
            description = "Fails if fullReleaseRuntimeClasspath has Analytics, ad ID, NDK, Perf or Remote Config."
            rootComponents.put(
                "fullReleaseRuntimeClasspath",
                configurations.named("fullReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent },
            )
        }
        tasks.register<FirebaseConfigCommittedCheckTask>("checkNoFirebaseConfigCommitted") {
            group = "verification"
            description = "Fails if git tracks a google-services.json or GoogleService-Info.plist."
            val git = providers.exec {
                commandLine("git", "ls-files", "-z")
                workingDir = rootDir
                // Checked by the task (fail closed), so a git failure is reported instead of aborting configuration.
                isIgnoreExitValue = true
            }
            gitExitCode.set(git.result.map { it.exitValue })
            trackedFiles.set(git.standardOutput.asText.map { text -> text.split('\u0000').filter { it.isNotEmpty() } })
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
        val FOSS_VARIANTS = listOf("fossDebug", "fossRelease")
        const val GOOGLE_SERVICES_JSON = "src/full/google-services.json"
        const val UPLOAD_MAPPING_PROPERTY = "telvy.crashlytics.uploadMapping"
    }
}
