plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// features-public §6.2: main code depends only on core/* and :data:youtube-api (AC-1).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.data.youtubeApi)
            implementation(projects.core.ui)
            implementation(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(projects.core.common)
            implementation(projects.core.model)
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
