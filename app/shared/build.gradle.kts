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
            implementation(projects.feature.video)
            implementation(projects.feature.playerUi)
            implementation(projects.player.api)
            implementation(projects.feature.channel)
            implementation(projects.feature.playlist)
            implementation(projects.feature.settings)
            // remote-control §3.9.
            implementation(projects.data.remoteApi)
            implementation(projects.data.remote)
            implementation(projects.feature.remote)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.compose.components.resources)
            implementation(projects.data.thirdpartyApi)
            implementation(projects.data.sponsorblock)
            implementation(projects.data.ryd)
            implementation(projects.data.dearrow)
            implementation(projects.feature.library)
            implementation(projects.data.youtubeInnertube)
            implementation(project.dependencies.platform(libs.koin.bom))
            api(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(projects.data.youtubeNewpipe)
        }
        getByName("desktopMain").dependencies {
            implementation(projects.player.mpv)
        }
        androidMain.dependencies {
            implementation(libs.koin.android)
            implementation(projects.player.media3)
            implementation(libs.androidx.activity)
            // screens-restyle §3.1: BackHandler for modals (platform Back on Android 16+).
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.lifecycle.process)
            // remote-sender §3.13 (PR-S3): RemoteTvSession and the MediaStyle notification of RemoteSenderService.
            implementation(libs.media3.session)
            implementation(libs.androidx.core.ktx)
        }
        // screens-restyle §3.1: platform Back (OnBackPressedDispatcher) while a modal is shown.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(projects.data.remoteTesting)
            // progressive-seek AC-7: the player inside TelvyAppContent (Android 16 Back during a seek gesture).
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(projects.player.testing)
            implementation(libs.androidx.test.core)
            // remote-sender §3.13: the notification artwork reads Coil's caches without any request (MockEngine).
            implementation(libs.ktor.client.mock)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(projects.player.testing)
            implementation(projects.data.thirdpartyTesting)
            implementation(projects.data.remoteTesting)
            implementation(libs.koin.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
        }
    }
}

// Robolectric runs offline with its SDK jar resolved here (covered by dependency verification), as in :app:android.
val robolectricSdk: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    robolectricSdk(libs.robolectric.android.all)
}

tasks.withType<Test>().matching { it.name.contains("AndroidHostTest") }.configureEach {
    val sdkJars: FileCollection = robolectricSdk
    inputs.files(sdkJars).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${sdkJars.singleFile.parentFile}")
    }
}

// settings-feature §3.8: licenses-extra.json (entries that are not Maven dependencies).
compose.resources {
    packageOfResClass = "tv.telvy.app.resources"
}
