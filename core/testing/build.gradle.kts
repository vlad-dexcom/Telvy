plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Test-only helpers: other modules may depend on this from test source sets only.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.common)
            api(projects.core.model)
            api(projects.core.security)
            api(libs.kotlin.test)
            api(libs.kotlinx.coroutines.test)
            api(libs.turbine)
        }
    }
}
