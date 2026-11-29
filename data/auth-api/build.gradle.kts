plugins {
    alias(libs.plugins.telvy.kmp.library)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.common)
            api(projects.core.model)
            api(projects.core.security)
            api(libs.kotlinx.coroutines.core)
        }
    }
}
