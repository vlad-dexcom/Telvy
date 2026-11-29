plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// Shared feature UI (features-public §3.2). A core module: no data/*, player/* or feature/* dependencies.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.designsystem)
            api(projects.core.resources)
            api(projects.core.model)
            api(projects.core.common)
            api(libs.compose.foundation)
            api(libs.coil.compose)
            implementation(libs.coil.network.ktor3)
            api(libs.ktor.client.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.core.navigation)
            implementation(projects.core.network)
            implementation(libs.ktor.client.mock)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
