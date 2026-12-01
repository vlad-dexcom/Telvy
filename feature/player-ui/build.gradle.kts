plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// features-public §3.7: the player screen. Engines are reached only through :player:api and the PlayerEngine hook
// that :app:* binds (AC-1).
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.player.api)
            api(projects.data.youtubeApi)
            // remote-control §3.7: the optional RemotePlaybackHub.
            api(projects.data.remoteApi)
            api(projects.core.navigation)
            api(projects.core.settings)
            implementation(projects.core.ui)
            implementation(projects.core.common)
            implementation(projects.core.model)
            implementation(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(projects.player.testing)
            implementation(projects.data.remoteTesting)
        }
        // screens-restyle §3.1 "Platform Back": Back through OnBackPressedDispatcher under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.activity.compose)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            // progressive-seek AC-18/AC-19: sprites through the app ImageLoader over a mock HTTP engine.
            implementation(libs.ktor.client.mock)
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
