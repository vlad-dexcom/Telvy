plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// AC-1: the YouTube API stays engine-neutral; `verifyYouTubeApiIsolation` (wired into `check` by the KMP convention
// plugin for this module and every :feature:* module) fails if NewPipeExtractor or Rhino is resolved.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.common)
            api(projects.core.model)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
