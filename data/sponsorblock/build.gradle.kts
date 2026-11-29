import com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation

plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// third-party spec §3: no auth plugin and no cookie storage on this module's own pinned client; results are held in
// memory only.
kotlin {
    android {
        // Tests also run here without Robolectric; core:common's default Log sink calls android.util.Log.
        compilations.withType<KotlinMultiplatformAndroidHostTestCompilation>().configureEach {
            isReturnDefaultValues = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.data.thirdpartyApi)
            api(projects.core.network)
            api(projects.core.settings)
            api(projects.core.common)
            api(projects.core.database)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.thirdpartyTesting)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
        }
    }
}

// Developer-only tasks (spec §3.9, AC-33): they talk to the real service and are never dependencies of check/prePr.
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
val desktopTestClasses = desktopTestCompilation.output.classesDirs
val desktopTestClasspath =
    files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
val fixtureDir =
    rootProject.layout.projectDirectory.dir("data/thirdparty-testing/src/jvmCommonMain/resources/thirdparty")

tasks.register<Test>("recordFixtures") {
    group = "fixtures"
    description = "Re-records this service's response in :data:thirdparty-testing (bodies only, no headers)."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.recordFixtures", "true")
    systemProperty("telvy.fixtureDir", fixtureDir.asFile.absolutePath)
    filter { includeTestsMatching("*.FixtureRecordingTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Test>("liveSmokeTest") {
    group = "verification"
    description = "Runs the service against the real API (not part of check)."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.live", "true")
    filter { includeTestsMatching("*.LiveSmokeTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
