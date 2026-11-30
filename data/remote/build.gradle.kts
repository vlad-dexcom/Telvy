plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

// remote-control spec §3: Lounge client, command validation and pairing policy (commonMain); DIAL/SSDP (jvmCommonMain);
// Android multicast lock and network callback (androidMain). AC-23: no dependency on auth or the updater.
kotlin {
    android {
        compilations.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation>()
            .configureEach { isReturnDefaultValues = true }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.data.remoteApi)
            api(projects.core.common)
            api(projects.core.network)
            api(projects.core.security)
            api(projects.core.settings)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(projects.data.remoteTesting)
            implementation(projects.core.testing)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
        }
    }
}
