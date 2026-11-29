import com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation

plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

// Only the `full` Android flavor and Desktop depend on this module (updater spec §7 decision 1; foss: AC-28).
kotlin {
    android {
        // jvmCommonTest also runs here without Robolectric; core:common's Log calls android.util.Log.
        compilations.withType<KotlinMultiplatformAndroidHostTestCompilation>().configureEach {
            isReturnDefaultValues = true
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.data.updaterApi)
            api(projects.core.common)
            api(projects.core.network)
            api(projects.core.settings)
            implementation(projects.core.security)
            api(libs.okio)
            implementation(libs.kotlinx.serialization.json)
            implementation(project.dependencies.platform(libs.koin.bom))
            api(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
        // Throw-away Ed25519 keys are generated at test time (BouncyCastle, test scope only).
        getByName("jvmCommonTest").dependencies {
            implementation(libs.bouncycastle.bcprov)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.koin.test)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.koin.test)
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
