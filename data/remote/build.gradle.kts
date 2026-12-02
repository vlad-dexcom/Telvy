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
        // remote-control AC-58: the Wi-Fi multicast lock under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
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

// Robolectric runs offline with its SDK jar resolved here (covered by dependency verification), as in :data:updater.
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

// remote-sender §3.3/§3.10: developer-only recording against the real Lounge; never a dependency of check/prePr.
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")

tasks.register<Test>("recordSenderFixtures") {
    group = "fixtures"
    description = "Records the sender side of the real Lounge with a throw-away screen (identifiers replaced)."
    testClassesDirs = desktopTestCompilation.output.classesDirs
    classpath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
    systemProperty("telvy.recordSenderFixtures", "true")
    systemProperty(
        "telvy.fixtureDir",
        rootProject.layout.projectDirectory.dir(
            "data/remote-testing/src/commonMain/resources/fixtures"
        ).asFile.absolutePath,
    )
    filter { includeTestsMatching("*.SenderFixtureRecordingTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Test>("liveSenderCheck") {
    group = "verification"
    description = "Pairs the sender with a real Telvy TV by its link code (-PlinkCode=…); not part of check."
    testClassesDirs = desktopTestCompilation.output.classesDirs
    classpath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
    systemProperty("telvy.linkCode", providers.gradleProperty("linkCode").getOrElse(""))
    filter { includeTestsMatching("*.LiveSenderCheckTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
