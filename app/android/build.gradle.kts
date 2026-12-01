plugins {
    alias(libs.plugins.telvy.android.application)
    alias(libs.plugins.aboutlibraries.android)
}

android {
    // versionName/versionCode come from `telvy.version` (gradle.properties) via the convention plugin (packaging §3.1).
    // settings-feature §3.7: the in-app language needs every language's resources in the install.
    bundle {
        language {
            enableSplit = false
        }
    }
    // voice-search §3.5: searchable.xml's suggest authority, equal to the provider's "${applicationId}.globalsearch"
    // per flavor, so full and foss can be installed side by side.
    buildFeatures {
        resValues = true
    }
    productFlavors.configureEach {
        val applicationId = defaultConfig.applicationId + applicationIdSuffix.orEmpty()
        resValue("string", "global_search_authority", "$applicationId.globalsearch")
    }
    testOptions {
        // Robolectric needs the merged manifest/resources of the variant under test.
        unitTests.isIncludeAndroidResources = true
    }
}

// tv-performance §3.2: one Baseline + Startup Profile for both flavors, generated on demand from the foss build by
// :baselineprofile (`./gradlew :app:android:generateBaselineProfile`) and committed under src/main/generated.
baselineProfile {
    mergeIntoMain = true
    saveInSrc = true
    automaticGenerationDuringBuild = false
    variants {
        create("fossRelease") { from(project(projects.baselineprofile.path)) }
    }
}

// settings-feature §3.8: per-variant license metadata (res/raw/aboutlibraries.json), generated offline, so `foss`
// lists exactly its own runtime classpath (no Firebase). Read by the app's LicenseCatalog.
aboutLibraries {
    offlineMode = true
    collect {
        fetchRemoteLicense = false
        fetchRemoteFunding = false
    }
    export {
        excludeFields.addAll("developers", "funding", "organization", "scm")
    }
    library {
        duplicationMode = com.mikepenz.aboutlibraries.plugin.DuplicateMode.MERGE
    }
}

// Robolectric runs offline with its SDK jar resolved here, so the jar is covered by dependency verification
// instead of being downloaded at test time.
val robolectricSdk: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    implementation(projects.app.shared)
    // voice-search §3.4: MainActivity.onSearchRequested posts to SearchRequests; §3.5: provider and trampoline.
    implementation(projects.feature.search)
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.data.youtubeApi)
    implementation(projects.data.updaterApi)
    // Self-update only in `full` (updater spec §7 decision 1; foss guard: checkFossDependencies, AC-28).
    "fullImplementation"(projects.data.updater)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.android)
    implementation(libs.androidx.activity.compose)
    // tv-performance §3.2: installs the bundled Baseline Profile on sideloaded installs (ART compiles it when idle).
    implementation(libs.androidx.profileinstaller)
    implementation(projects.core.crash)
    implementation(projects.core.settings)
    implementation(libs.kotlinx.coroutines.core)

    // crash-reporting §3.3: Firebase only in `full`; never implementation/fossImplementation.
    "fullImplementation"(platform(libs.firebase.bom))
    "fullImplementation"(libs.firebase.crashlytics)

    testImplementation(libs.koin.test)
    testImplementation(projects.feature.update)
    testImplementation(projects.feature.home)
    testImplementation(projects.data.youtubeTesting)
    testImplementation(projects.feature.playerUi)
    testImplementation(projects.core.model)
    testImplementation(projects.core.resources)
    testImplementation(projects.feature.settings)
    testImplementation(projects.data.remote)
    testImplementation(libs.kotlin.test.junit)
    // voice-search AC-17/AC-21: account-side types the external surface must never create.
    testImplementation(projects.core.testing)
    testImplementation(projects.core.security)
    testImplementation(projects.core.database)
    testImplementation(projects.data.authApi)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    robolectricSdk(libs.robolectric.android.all)
    // Types that Koin verify() cannot see as definitions (constructor arguments built inside a definition).
    testImplementation(libs.okio)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.sqldelight.coroutines.extensions)
}

tasks.withType<Test>().configureEach {
    val sdkJars: FileCollection = robolectricSdk
    inputs.files(sdkJars).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${sdkJars.singleFile.parentFile}")
    }
}
