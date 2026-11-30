plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Test-only helpers (remote-control spec §3.10): other modules may depend on this from test source sets only.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.remoteApi)
            api(projects.core.testing)
            api(libs.ktor.client.mock)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("jvmCommonMain").dependencies {
            api(projects.data.remote)
        }
    }
}
