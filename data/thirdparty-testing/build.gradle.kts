plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Test-only helpers (third-party spec §3.9): other modules may depend on this from test source sets only. The recorded
// fixtures live once in jvmCommonMain resources and are shared by :data:sponsorblock, :data:ryd and :data:dearrow.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.thirdpartyApi)
            api(projects.core.testing)
            api(libs.ktor.client.mock)
        }
    }
}
