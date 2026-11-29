plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// features-public §3.6: video details. Depends only on contracts (:data:youtube-api, :data:thirdparty-api) and
// core/* (AC-1; third-party AC-32).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.data.youtubeApi)
            implementation(projects.data.thirdpartyApi)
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
            implementation(projects.data.thirdpartyTesting)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
