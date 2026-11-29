plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// Contracts only (updater spec §7 decision 1): used by :feature:update and :app:shared in every build, including foss.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
