plugins {
    alias(libs.plugins.telvy.kmp.library)
}

// crash-reporting §3.1: depends on :core:common and :core:settings only; no network (AC-14).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.common)
            api(projects.core.settings)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.core.testing)
        }
    }
}

// AC-14: nothing in the resolved Desktop runtime classpath can upload crash data.
val checkNoNetworkDependencies = tasks.register<NoNetworkDependenciesCheckTask>("checkNoNetworkDependencies") {
    group = "verification"
    description = "Fails if :core:crash resolves :core:network, Ktor or OkHttp."
    rootComponents.put(
        "desktopRuntimeClasspath",
        configurations.named("desktopRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent },
    )
}
tasks.named("check") { dependsOn(checkNoNetworkDependencies) }
