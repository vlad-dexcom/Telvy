plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// library §1: main code depends only on :core:*, :data:youtube-api and :data:auth-api; implementations
// (:data:youtube-innertube, :data:auth) are wired only in :app:shared.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(projects.data.authApi)
            api(projects.core.ui)
            api(projects.core.database)
            api(projects.core.settings)
            implementation(projects.core.security)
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
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
