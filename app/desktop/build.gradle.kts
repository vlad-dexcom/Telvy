import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.telvy.desktop.application)
}

dependencies {
    implementation(projects.app.shared)
    implementation(projects.data.updater)
    implementation(projects.core.resources)
    implementation(projects.core.common)
    implementation(projects.core.settings)
    implementation(projects.core.crash)
    implementation(projects.feature.playerUi)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(projects.core.testing)
    testImplementation(projects.data.youtubeTesting)
    testImplementation(projects.core.model)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.koin.test)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.compose.ui.test)
    // Types that Koin verify() cannot see as definitions (constructor arguments built inside a definition).
    testImplementation(libs.okio)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.sqldelight.coroutines.extensions)
    // Only for regenerating gradle/verification-metadata.xml: resolve native artifacts of every desktop OS.
    if (providers.gradleProperty("telvy.allDesktopTargets").isPresent) {
        with(compose.desktop) {
            listOf(linux_x64, linux_arm64, windows_x64, windows_arm64, macos_x64, macos_arm64)
                .forEach { implementation(it) }
        }
    }
}

// player-mpv AC-33: the verified libmpv natives of this OS ship as app resources (`natives/mpv`), where MpvRuntime
// finds them through `compose.application.resources.dir` (set by `run` and by the packaged launchers).
val mpvNatives by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("telvy-mpv-natives")) }
}
dependencies { mpvNatives(projects.player.mpv) }
val mpvAppResources by tasks.registering(Sync::class) {
    from(mpvNatives) { into("common/natives/mpv") }
    into(layout.buildDirectory.dir("mpvAppResources"))
}

compose.desktop {
    application {
        mainClass = "tv.telvy.desktop.MainKt"
        nativeDistributions {
            appResourcesRootDir.set(layout.buildDirectory.dir("mpvAppResources"))
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "Telvy"
            packageVersion = "0.1.0"
            vendor = "Telvy"
            licenseFile.set(rootProject.file("LICENSE"))
            macOS {
                bundleID = "tv.telvy.desktop"
                // macOS rejects app versions with a zero major component.
                packageVersion = "1.0.0"
            }
            windows {
                // Fixed forever: MSI upgrades are matched by this UUID.
                upgradeUuid = "7b2dffeb-4729-487a-a01c-e0d0a1465a11"
                menu = true
            }
            linux {
                packageName = "telvy"
            }
        }
        buildTypes.release.proguard {
            isEnabled = false
        }
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(mpvAppResources) }
