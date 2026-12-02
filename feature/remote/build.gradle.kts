plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// remote-control §3.8: pairing prompt, connection notice, link-code screen and the Settings section content.
// remote-sender §3.7: the phone's Connect/remote screens, mini-controller and "Linked TVs" (package `sender`); the
// now-playing title comes from :data:youtube-api (§3.5). Depends only on contracts (:data:*-api) and :core:*.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.remoteApi)
            api(projects.data.youtubeApi)
            api(projects.core.settings)
            api(projects.core.security)
            implementation(projects.core.common)
            implementation(projects.core.model)
            implementation(projects.core.designsystem)
            implementation(projects.core.ui)
            implementation(projects.core.resources)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.remoteTesting)
            implementation(projects.data.youtubeTesting)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
