plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.navigation.compose)
            api(projects.core.model)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(libs.compose.foundation)
            implementation(compose.desktop.currentOs)
        }
    }
}
