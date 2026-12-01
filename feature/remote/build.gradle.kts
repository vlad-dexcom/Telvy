plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// remote-control §3.8: pairing prompt, connection notice, link-code screen and the Settings section content. Depends
// only on the remote-control contracts (:data:remote-api) and :core:*.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.remoteApi)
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
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
