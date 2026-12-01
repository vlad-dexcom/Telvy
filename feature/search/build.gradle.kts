plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// features-public §3.5: depends on the YouTube contracts (:data:youtube-api) only, never on an implementation.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(projects.core.ui)
            implementation(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(projects.core.common)
            api(projects.core.database)
            api(projects.core.settings)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(libs.kotlinx.coroutines.test)
        }
        // screens-restyle §3.1 "Platform Back": Back through OnBackPressedDispatcher under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.activity.compose)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}

// Robolectric runs offline with its SDK jar resolved here (covered by dependency verification), as in :app:android.
val robolectricSdk: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    robolectricSdk(libs.robolectric.android.all)
}

tasks.withType<Test>().matching { it.name.contains("AndroidHostTest") }.configureEach {
    val sdkJars: FileCollection = robolectricSdk
    inputs.files(sdkJars).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${sdkJars.singleFile.parentFile}")
    }
}
