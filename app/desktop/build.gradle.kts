import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.telvy.desktop.application)
    alias(libs.plugins.aboutlibraries)
}

dependencies {
    implementation(projects.app.shared)
    implementation(projects.data.updater)
    implementation(projects.core.resources)
    implementation(projects.core.common)
    implementation(projects.core.settings)
    implementation(projects.core.crash)
    implementation(projects.feature.playerUi)
    implementation(projects.feature.settings)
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

// packaging §3.1: the app's real version (jpackage only knows the CFBundle version on macOS), read by appVersion().
val telvyVersion = TelvyVersion.parse(providers.gradleProperty(TelvyVersion.PROPERTY).get())
val generatedVersionResource = layout.buildDirectory.dir("generated/telvyVersion")
val writeVersionResource by tasks.registering(WriteProperties::class) {
    destinationFile.set(generatedVersionResource.map { it.file(TelvyVersion.RESOURCE) })
    property(TelvyVersion.PROPERTY, telvyVersion.versionName)
}
sourceSets.main {
    resources.srcDir(files(generatedVersionResource).builtBy(writeVersionResource))
}

compose.desktop {
    application {
        mainClass = "tv.telvy.desktop.MainKt"
        nativeDistributions {
            appResourcesRootDir.set(layout.buildDirectory.dir("mpvAppResources"))
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "Telvy"
            packageVersion = telvyVersion.versionName
            vendor = "Telvy"
            licenseFile.set(rootProject.file("LICENSE"))
            // app-shells §3.4: everything jdeps reports for the runtime classpath (checked by verifyRuntimeModules);
            // java.sql is needed by the SQLite JDBC driver.
            modules(
                "java.instrument",
                "java.management",
                "java.net.http",
                "java.sql",
                "jdk.dynalink",
                "jdk.security.auth",
                "jdk.unsupported",
            )
            // Generated from tools/branding (release art); dev runs use src/main/resources/icon/telvy-dev.png.
            macOS {
                iconFile.set(project.file("icons/telvy.icns"))
                bundleID = "tv.telvy.desktop"
                // macOS rejects a zero major; CFBundle version = 1.0.<versionCode> (packaging §7 decision 1, AC-5).
                packageVersion = telvyVersion.macBundleVersion
                dmgPackageVersion = telvyVersion.macBundleVersion
            }
            windows {
                iconFile.set(project.file("icons/telvy.ico"))
                // Fixed forever: MSI upgrades are matched by this UUID.
                upgradeUuid = "7b2dffeb-4729-487a-a01c-e0d0a1465a11"
                menu = true
            }
            linux {
                packageName = "telvy"
                iconFile.set(project.file("icons/telvy.png"))
            }
        }
        buildTypes.release.proguard {
            isEnabled = false
        }
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(mpvAppResources) }

// app-shells AC-21a: the jlinked runtime of the packaged app must contain every JDK module the classpath needs.
val jvmToolchainVersion = libs.versions.jvmToolchain.get().toInt()
val verifyRuntimeModules by tasks.registering(RuntimeModulesCheckTask::class) {
    group = "verification"
    description = "Fails if the desktop runtime classpath needs a JDK module missing from nativeDistributions.modules."
    val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(jvmToolchainVersion)) }
    val jdepsName = if (System.getProperty("os.name").startsWith("Windows")) "bin/jdeps.exe" else "bin/jdeps"
    jdeps.set(launcher.map { it.metadata.installationPath.file(jdepsName) })
    mainJar.set(tasks.jar.flatMap { it.archiveFile })
    classpath.from(configurations.runtimeClasspath)
    jvmVersion.set(jvmToolchainVersion)
    declaredModules.set(provider { compose.desktop.application.nativeDistributions.modules })
    report.set(layout.buildDirectory.file("reports/runtimeModules.txt"))
}
tasks.named("check") { dependsOn(verifyRuntimeModules) }
// settings-feature §3.8: license metadata of the runtime classpath, generated offline at build time and packaged as
// the `aboutlibraries.json` resource (read by the LicenseCatalog together with app/shared licenses-extra.json).
val generatedLicenses = layout.buildDirectory.dir("generated/aboutlibraries")
aboutLibraries {
    offlineMode = true
    collect {
        fetchRemoteLicense = false
        fetchRemoteFunding = false
    }
    export {
        outputFile = generatedLicenses.map { it.file("aboutlibraries.json") }
        variant = "runtimeClasspath"
        excludeFields.addAll("developers", "funding", "organization", "scm")
    }
    library {
        duplicationMode = com.mikepenz.aboutlibraries.plugin.DuplicateMode.MERGE
    }
}
val exportLicenses = tasks.named("exportLibraryDefinitions")
sourceSets.main {
    resources.srcDir(files(generatedLicenses).builtBy(exportLicenses))
}
// packaging AC-5: the test checks the generated resource against the Gradle property.
tasks.withType<Test>().configureEach {
    systemProperty("telvy.expectedVersion", telvyVersion.versionName)
}
