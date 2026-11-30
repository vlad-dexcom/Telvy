plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// features-public §3.4, home-personalized AC-11: depends on the contracts (:data:youtube-api, :data:auth-api) only,
// never on an implementation.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(projects.data.authApi)
            api(projects.core.ui)
            implementation(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(projects.core.common)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
