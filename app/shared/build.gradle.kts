plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.navigation)
            api(projects.core.designsystem)
            implementation(projects.core.resources)
            implementation(projects.core.common)
            implementation(projects.core.model)
            implementation(projects.core.network)
            implementation(projects.core.security)
            implementation(projects.core.settings)
            api(projects.core.crash)
            implementation(projects.core.database)
            implementation(projects.core.ui)
            implementation(projects.data.auth)
            implementation(projects.feature.auth)
            implementation(projects.data.updaterApi)
            implementation(projects.feature.update)
            implementation(projects.data.youtubeApi)
            implementation(projects.feature.home)
            implementation(projects.feature.search)
            implementation(project.dependencies.platform(libs.koin.bom))
            api(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(projects.data.youtubeNewpipe)
        }
        androidMain.dependencies {
            implementation(libs.koin.android)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(libs.koin.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}
