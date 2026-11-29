import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.telvy.desktop.application)
}

dependencies {
    implementation(projects.core.common)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.foundation)
    implementation(libs.kotlinx.coroutines.swing)
    // Only for regenerating gradle/verification-metadata.xml: resolve native artifacts of every desktop OS.
    if (providers.gradleProperty("telvy.allDesktopTargets").isPresent) {
        with(compose.desktop) {
            listOf(linux_x64, linux_arm64, windows_x64, windows_arm64, macos_x64, macos_arm64)
                .forEach { implementation(it) }
        }
    }
}

compose.desktop {
    application {
        mainClass = "tv.telvy.desktop.MainKt"
        nativeDistributions {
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
