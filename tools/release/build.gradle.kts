plugins {
    id("org.jetbrains.kotlin.jvm")
    application
    alias(libs.plugins.telvy.detekt)
    alias(libs.plugins.telvy.kover)
}

// packaging §3.4: the release checks (preflight, check-apk, check-dmg, checksums, verify-public). Reads public
// files only: never a private key or a password. Runs on the maintainer's Mac (docs/release.md).
kotlin {
    jvmToolchain(libs.versions.jvmToolchain.get().toInt())
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

application {
    applicationName = "release-tool"
    mainClass = "tv.telvy.tools.release.MainKt"
}

dependencies {
    implementation(projects.data.updater)
    // :data:updater exposes koin-core as `api` but takes its version from a non-transitive BOM.
    implementation(platform(libs.koin.bom))
    implementation(libs.apksig)

    testImplementation(libs.kotlin.test.junit)
}

// packaging AC-13, release-ci AC-6/AC-9(b): script tests run the shell scripts of this directory.
tasks.withType<Test>().configureEach {
    systemProperty("telvy.release.scriptsDir", layout.projectDirectory.asFile.absolutePath)
    systemProperty("telvy.release.repositoryRoot", rootDir.absolutePath)
    inputs.files(fileTree(layout.projectDirectory) { include("*.sh", "ci/**", "apk-signer-sha256.txt", "notes/**") })
}
