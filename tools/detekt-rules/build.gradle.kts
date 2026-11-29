import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.telvy.detekt)
    id("org.jetbrains.kotlin.jvm")
}

// Runs inside detekt 1.23.x, which embeds Kotlin 2.0.21: compile against that stdlib and language level so the
// rule's bytecode and metadata are readable at runtime. The convention plugin does not add this module as a
// detektPlugin to itself.
kotlin {
    jvmToolchain(libs.versions.jvmToolchain.get().toInt())
    coreLibrariesVersion = libs.versions.detekt.kotlin.get()
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_0)
        apiVersion.set(KotlinVersion.KOTLIN_2_0)
        jvmTarget.set(JvmTarget.fromTarget(libs.versions.jvmToolchain.get()))
        // Kotlin 2.4 reports language version 2.0 as deprecated; that warning is expected here.
        allWarningsAsErrors.set(false)
        freeCompilerArgs.add("-Xsuppress-version-warnings")
    }
}

dependencies {
    compileOnly(libs.detekt.api)
    testImplementation(libs.detekt.api)
    testImplementation(libs.detekt.test)
    // Built-in rules configured in config/detekt/detekt.yml whose configuration is tested here.
    testImplementation(libs.detekt.rules.style)
    testImplementation(libs.detekt.core)
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach {
    val config = rootProject.file("config/detekt/detekt.yml")
    inputs.file(config).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("telvy.detektConfig", config.absolutePath)
}
