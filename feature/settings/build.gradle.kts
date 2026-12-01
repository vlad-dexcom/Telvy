plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// settings-feature §6: main code depends only on :core:*, :data:*-api and :player:api (verifyFeatureDependencies).
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.settings)
            api(projects.core.security)
            api(projects.core.crash)
            api(projects.core.common)
            api(projects.core.model)
            api(projects.data.authApi)
            api(projects.data.thirdpartyApi)
            api(projects.player.api)
            implementation(projects.core.navigation)
            implementation(projects.core.ui)
            implementation(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.thirdpartyTesting)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        // screens-restyle §3.1 "Platform Back": Back through OnBackPressedDispatcher under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.activity.compose)
        }
        getByName("desktopTest").dependencies {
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
