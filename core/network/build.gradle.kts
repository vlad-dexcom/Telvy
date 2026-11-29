plugins {
    alias(libs.plugins.telvy.kmp.library)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.common)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.logging)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(libs.ktor.client.okhttp)
            // createMediaOkHttpClient() returns an OkHttpClient (player-media3 spec §7 decision 2).
            api(libs.okhttp)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
