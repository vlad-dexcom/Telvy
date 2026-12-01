plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// Depends only on the updater contracts (:data:updater-api) — never on :data:updater (foss must not ship it).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.data.updaterApi)
            implementation(projects.core.common)
            implementation(projects.core.designsystem)
            implementation(projects.core.ui)
            implementation(projects.core.resources)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
