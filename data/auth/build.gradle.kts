plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// AC-18: no dependency on :core:settings or :core:database — SecureStorage is the only persistence.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.authApi)
            api(projects.core.network)
            implementation(projects.core.common)
            implementation(projects.core.security)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
    }
}
