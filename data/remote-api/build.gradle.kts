plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// remote-control spec §3.1–§3.2: contracts only (commonMain), so :feature:* and :feature:player-ui may depend on it.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.model)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
        }
    }
}
