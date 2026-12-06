import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import java.util.zip.GZIPInputStream

plugins {
    alias(libs.plugins.telvy.kmp.library)
}

kotlin {
    extensions.configure<KotlinMultiplatformAndroidLibraryTarget> {
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.file("consumer-rules.pro")
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.data.youtubeApi)
            api(libs.ktor.client.core)
            implementation(projects.core.common)
            implementation(projects.core.network)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(libs.newpipe.extractor)
            implementation(libs.rhino)
            implementation(libs.jsoup)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(projects.data.youtubeTesting)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// §7 decision 6: NewPipe declares the javax.script engine, but extraction only uses Rhino core; excluding it removes an
// extra script entry point.
configurations.configureEach {
    exclude(group = "org.mozilla", module = "rhino-engine")
}

// Developer-only tasks (spec §3.5, AC-37): never dependencies of `check`/`prePr`, they talk to real YouTube.
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
val desktopTestClasses = desktopTestCompilation.output.classesDirs
val desktopTestClasspath =
    files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)

tasks.register<Test>("recordFixtures") {
    group = "fixtures"
    description = "Re-records the HTTP fixtures in src/jvmCommonTest/resources/fixtures against real YouTube."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.recordFixtures", "true")
    providers.gradleProperty("fixtureTests").orNull?.let { pattern -> filter { includeTestsMatching(pattern) } }
    outputs.upToDateWhen { false }
    // Drop shared bodies (player JS, large responses) that no exchange references any more.
    val fixtures = layout.projectDirectory.dir("src/jvmCommonTest/resources/fixtures").asFile
    doLast {
        val refs = fixtures.walkTopDown().filter { it.isFile && it.name.endsWith(".json.gz") }.flatMap { file ->
            val text = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }
            Regex("\"bodyRef\":\"([0-9a-f]+)\"").findAll(text).map { it.groupValues[1] }
        }.toSet()
        File(fixtures, "_shared").listFiles().orEmpty()
            .filter { it.name.removeSuffix(".txt.gz") !in refs }
            .forEach { it.delete() }
    }
}

tasks.register<Test>("liveSmokeTest") {
    group = "verification"
    description = "Runs the YouTubeSourceContract against real YouTube (manual/nightly, not part of check)."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.live", "true")
    filter { includeTestsMatching("*.NewPipeYouTubeSourceContractTest") }
    outputs.upToDateWhen { false }
}

// signed-in-streams §3.4 item 2, AC-18: downloads the players pinned in player-fixtures.json (SHA-256-checked, into
// build/playerjs, never committed), asserts their recorded n/sig vectors and prepares the live player. Needs network;
// run for PRs touching the extractor and for releases, and record the result in the PR description.
tasks.register<Test>("playerJsCheck") {
    group = "verification"
    description = "Checks Telvy's n/sig extractor against the pinned and the live YouTube TV player JS (network)."
    testClassesDirs = desktopTestClasses
    classpath = desktopTestClasspath
    systemProperty("telvy.playerJsCheck", "true")
    systemProperty("telvy.playerJsCache", layout.buildDirectory.dir("playerjs").get().asFile.absolutePath)
    providers.gradleProperty("telvy.playerJsDir").orNull?.let { systemProperty("telvy.playerJsDir", it) }
    filter { includeTestsMatching("*.PlayerJsCheckTest") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
