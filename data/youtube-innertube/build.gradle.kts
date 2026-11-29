import com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation

plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

// AC-1: no dependency on :data:youtube-newpipe, :core:database or :core:settings (results are held in memory only).
// `verifyYouTubeApiIsolation` (build-logic, wired into `check`) enforces it on the resolved graph.
kotlin {
    android {
        // jvmCommonTest also runs here without Robolectric; core:common's default Log sink calls android.util.Log.
        compilations.withType<KotlinMultiplatformAndroidHostTestCompilation>().configureEach {
            isReturnDefaultValues = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(projects.data.authApi)
            api(projects.core.network)
            implementation(projects.data.auth)
            implementation(projects.core.common)
            implementation(projects.core.model)
            implementation(projects.core.security)
            implementation(libs.kotlinx.serialization.json)
            // Only to add a filter to core:network's Logging plugin (no new artifact).
            implementation(libs.ktor.client.logging)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
    }
}

// Developer-only tasks (spec §3.4, AC-33): never dependencies of `check`/`prePr`. Both need a dedicated test Google
// account signed in through the device flow (the user code is printed on the console).
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
val desktopTestClasses = desktopTestCompilation.output.classesDirs
val desktopTestClasspath =
    files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)

// Names, channel IDs and avatar URLs of the test account to scrub (comma-separated); kept outside the repository.
val privateTerms = providers.environmentVariable("TELVY_FIXTURE_PRIVATE_TERMS")

tasks.register<Test>("recordFixtures") {
    group = "fixtures"
    description = "Re-records src/jvmCommonTest/resources/fixtures with a dedicated test Google account."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.recordFixtures", "true")
    privateTerms.orNull?.let { environment("TELVY_FIXTURE_PRIVATE_TERMS", it) }
    filter { includeTestsMatching("*.FixtureRecordingTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Test>("liveSmokeTest") {
    group = "verification"
    description = "Runs AuthenticatedYouTubeContract against real YouTube with a test account (not part of check)."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.live", "true")
    filter { includeTestsMatching("*.LiveSmokeTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
