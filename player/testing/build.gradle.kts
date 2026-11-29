plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Test-only helpers: other modules may depend on this from test source sets only.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.player.api)
            api(projects.core.testing)
        }
        // The contract suite declares @Test methods in main code; on JVM they need the JUnit-backed annotations,
        // which kotlin-test only selects automatically for test compilations.
        getByName("jvmCommonMain").dependencies {
            api(libs.kotlin.test.junit)
        }
    }
}
