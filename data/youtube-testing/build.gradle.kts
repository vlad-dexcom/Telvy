plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Test-only helpers: other modules may depend on this from test source sets only. NewPipe-free (youtube-newpipe AC-1):
// the NewPipe-specific fixture replay lives in :data:youtube-newpipe's own test sources.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(projects.core.testing)
        }
        getByName("jvmCommonMain").dependencies {
            // The contract suite declares @Test methods in main code; on JVM they need the JUnit-backed annotations.
            api(libs.kotlin.test.junit)
        }
    }
}
