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
        getByName("desktopTest").dependencies {
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
