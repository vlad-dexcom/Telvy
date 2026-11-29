plugins {
    id("org.jetbrains.kotlin.jvm")
    application
    alias(libs.plugins.telvy.detekt)
    alias(libs.plugins.telvy.kover)
}

// Offline release-manifest signing tool (updater spec §3.4). Runs only on the operator's air-gapped machine; see
// docs/updates.md. `:data:updater` and `:core:security` are KMP modules: their Desktop (JVM) variant is selected by
// the Kotlin platform attribute.
kotlin {
    jvmToolchain(libs.versions.jvmToolchain.get().toInt())
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

application {
    applicationName = "update-signer"
    mainClass = "tv.telvy.tools.updatesigner.MainKt"
}

dependencies {
    implementation(projects.data.updater)
    // :data:updater exposes koin-core as `api` but takes its version from a non-transitive BOM.
    implementation(platform(libs.koin.bom))
    implementation(projects.core.security)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.kotlin.test.junit)
}
