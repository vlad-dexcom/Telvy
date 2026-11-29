plugins {
    alias(libs.plugins.telvy.android.application)
}

android {
    defaultConfig {
        versionCode = 1
        versionName = "0.1.0"
    }
    testOptions {
        // Robolectric needs the merged manifest/resources of the variant under test.
        unitTests.isIncludeAndroidResources = true
    }
}

// Robolectric runs offline with its SDK jar resolved here, so the jar is covered by dependency verification
// instead of being downloaded at test time.
val robolectricSdk: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    implementation(projects.app.shared)
    implementation(projects.data.updaterApi)
    // Self-update only in `full` (updater spec §7 decision 1; foss guard: checkFossDependencies, AC-28).
    "fullImplementation"(projects.data.updater)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.android)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.koin.test)
    testImplementation(projects.feature.update)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.robolectric)
    robolectricSdk(libs.robolectric.android.all)
    // Types that Koin verify() cannot see as definitions (constructor arguments built inside a definition).
    testImplementation(libs.okio)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.sqldelight.coroutines.extensions)
}

tasks.withType<Test>().configureEach {
    val sdkJars: FileCollection = robolectricSdk
    inputs.files(sdkJars).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${sdkJars.singleFile.parentFile}")
    }
}
