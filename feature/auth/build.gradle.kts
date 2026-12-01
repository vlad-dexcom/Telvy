plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// AC-41: depends only on the auth contracts (:data:auth-api), core/* and libraries — never on :data:auth.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.data.authApi)
            implementation(projects.core.common)
            implementation(projects.core.designsystem)
            implementation(projects.core.ui)
            implementation(projects.core.resources)
            implementation(libs.kotlinx.coroutines.core)
            api(libs.lifecycle.viewmodel.compose)
        }
        // QR encoding: zxing `core` only (pure Java) — no javase/android artifacts, no AWT/ImageIO.
        getByName("jvmCommonMain").dependencies {
            implementation(libs.zxing.core)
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
