plugins {
    alias(libs.plugins.telvy.kmp.library)
    alias(libs.plugins.telvy.compose)
}

// Desktop-only engine (spec player-mpv §7 decision 1): all code lives in desktopMain/desktopTest; the Android target
// of the convention compiles empty.
kotlin {
    sourceSets {
        getByName("desktopMain").dependencies {
            api(projects.player.api)
            implementation(projects.core.common)
            implementation(projects.core.network)
            implementation(libs.jna)
            implementation(libs.jna.platform)
            implementation(libs.compose.foundation)
            implementation(project.dependencies.platform(libs.koin.bom))
            implementation(libs.koin.core)
        }
        getByName("desktopTest").dependencies {
            implementation(projects.player.testing)
            implementation(libs.ktor.client.mock)
            implementation(libs.compose.ui.test)
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.koin.test)
        }
    }
}

// A supported OS without a lock entry (Windows/Linux until their natives are published) builds without natives.
val nativesPlatform = MpvNativesLock.read(file("natives.lock.toml")).nativesPlatform().orEmpty()
val prepareMpvNatives by tasks.registering(PrepareMpvNativesTask::class) {
    group = "build"
    description = "Downloads (Gradle-cached), verifies and extracts the pinned libmpv natives for this OS/arch."
    lockFile = layout.projectDirectory.file("natives.lock.toml")
    platform = nativesPlatform
    cacheDir = layout.dir(provider { gradle.gradleUserHomeDir.resolve("caches/telvy-libmpv") })
    nativesDir = layout.buildDirectory.dir("natives/${nativesPlatform.ifEmpty { "unsupported" }}")
    manifestResourcesDir = layout.buildDirectory.dir("generated/mpvNativesManifest")
}

// Hook for `:app:desktop`/`packaging` (spec AC-33): the verified natives directory of the current OS, to be added to
// `compose.desktop.application.nativeDistributions.appResourcesRootDir` as `natives/mpv`.
val mpvNativesElements by configurations.registering {
    isCanBeConsumed = true
    isCanBeResolved = false
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("telvy-mpv-natives")) }
}
artifacts { add(mpvNativesElements.name, prepareMpvNatives.flatMap { it.nativesDir }) { builtBy(prepareMpvNatives) } }

kotlin.sourceSets.getByName("desktopMain").resources.srcDir(prepareMpvNatives.flatMap { it.manifestResourcesDir })

tasks.named<Test>("desktopTest") {
    dependsOn(prepareMpvNatives)
    // Local val: a lambda referencing a script-level property would capture the script (configuration cache).
    val nativesDirPath = prepareMpvNatives.flatMap { it.nativesDir }.map { it.asFile.absolutePath }
    inputs.dir(prepareMpvNatives.flatMap { it.nativesDir }).withPropertyName("mpvNatives")
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dtelvy.mpv.nativesDir=${nativesDirPath.get()}") }
    // Each contract test plays real media; keep them sequential and bounded (spec AC-13).
    maxParallelForks = 1
}

// Prototype harness (spec §4.1, AC-1…AC-6): a debug window on the test classpath, never shipped.
tasks.register<JavaExec>("runMpvPrototype") {
    group = "verification"
    description = "Opens the player-mpv prototype window (manual AC-1…AC-6)."
    dependsOn(prepareMpvNatives, "desktopTestClasses")
    val testCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
    classpath = files(testCompilation.output.allOutputs, testCompilation.runtimeDependencyFiles)
    mainClass = "tv.telvy.player.mpv.prototype.PrototypeHarnessKt"
    val nativesDirPath = prepareMpvNatives.flatMap { it.nativesDir }.map { it.asFile.absolutePath }
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dtelvy.mpv.nativesDir=${nativesDirPath.get()}") }
    providers.gradleProperty("mpvArgs").orNull?.let { args(it.split(' ')) }
    val classpathFile = layout.buildDirectory.file("prototype-media/classpath.txt")
    doFirst { classpathFile.get().asFile.apply { parentFile.mkdirs() }.writeText(classpath.asPath) }
}
