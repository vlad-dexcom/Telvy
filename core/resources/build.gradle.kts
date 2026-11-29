plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

kotlin {
    android {
        // Compose resources are packaged into the Android library as assets.
        androidResources.enable = true
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.components.resources)
        }
        // Skiko native runtime: getString() reads the system theme on desktop.
        getByName("desktopTest").dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}

// Shared strings for every module: `tv.telvy.core.resources.Res`.
// Adding a language = adding `composeResources/values-<lang>/strings.xml`, no code changes.
compose.resources {
    publicResClass = true
    packageOfResClass = "tv.telvy.core.resources"
    generateResClass = always
}
