plugins {
    `kotlin-dsl`
}

group = "tv.telvy.buildlogic"

kotlin {
    jvmToolchain(libs.versions.jvmToolchain.get().toInt())
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.compose.compiler.gradle.plugin)
    implementation(libs.android.gradle.plugin)
    implementation(libs.compose.gradle.plugin)
    implementation(libs.detekt.gradle.plugin)
    implementation(libs.kover.gradle.plugin)
    // tv-performance §3.2: applied by telvy.android.application (consumer) and telvy.android.test (producer).
    implementation(libs.androidx.baselineprofile.gradle.plugin)
    // crash-reporting §3.5: applied only when google-services.json exists, always resolved and verified.
    implementation(libs.google.services.gradle.plugin)
    implementation(libs.firebase.crashlytics.gradle.plugin)
    // release-ci §3.9: checkWorkflows parses the GitHub Actions workflows.
    implementation(libs.snakeyaml.engine)

    testImplementation(libs.kotlin.test.junit)
}

// Tests read repository files outside this build (gradle.properties, .gitignore, the workflows); declare them as
// inputs so a cached test result cannot hide a change to them (a 0.1.1 version bump passed prePr from the cache).
tasks.test {
    inputs.file(rootProject.file("../gradle.properties")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.file("../.gitignore")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.file("../.github/workflows")).withPathSensitivity(PathSensitivity.RELATIVE)
}

gradlePlugin {
    plugins {
        register("kmpLibrary") {
            id = libs.plugins.telvy.kmp.library.get().pluginId
            implementationClass = "KmpLibraryConventionPlugin"
        }
        register("kmpAndroid") {
            id = libs.plugins.telvy.kmp.android.get().pluginId
            implementationClass = "KmpAndroidConventionPlugin"
        }
        register("compose") {
            id = libs.plugins.telvy.compose.get().pluginId
            implementationClass = "ComposeConventionPlugin"
        }
        register("androidApplication") {
            id = libs.plugins.telvy.android.application.get().pluginId
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidTest") {
            id = libs.plugins.telvy.android.test.get().pluginId
            implementationClass = "AndroidTestConventionPlugin"
        }
        register("desktopApplication") {
            id = libs.plugins.telvy.desktop.application.get().pluginId
            implementationClass = "DesktopApplicationConventionPlugin"
        }
        register("detekt") {
            id = libs.plugins.telvy.detekt.get().pluginId
            implementationClass = "DetektConventionPlugin"
        }
        register("kover") {
            id = libs.plugins.telvy.kover.get().pluginId
            implementationClass = "KoverConventionPlugin"
        }
    }
}
