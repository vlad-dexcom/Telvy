plugins {
    base
    alias(libs.plugins.telvy.detekt)
    alias(libs.plugins.telvy.kover)
}

// updater AC-39: no private signing key (update-signer key file or PEM) in any file tracked by git.
val checkNoPrivateKeys = tasks.register<PrivateKeyScanTask>("checkNoPrivateKeys") {
    repositoryDir.set(layout.projectDirectory)
}

// release-ci AC-1/AC-2: structural rules, actionlint and zizmor on .github/workflows (there is no PR CI).
val checkWorkflows = tasks.register<CheckWorkflowsTask>("checkWorkflows") {
    repositoryDir.set(layout.projectDirectory)
    searchPath.set(providers.environmentVariable("PATH").orElse(""))
}

// Mandatory local gate before publishing a PR (there is no CI for pull requests). Every dependency resolved here is
// checked against gradle/verification-metadata.xml, so this also enforces dependency verification.
tasks.register("prePr") {
    group = "verification"
    description = "Runs every pre-PR check: detekt/ktlint, lint, tests, Kover, all Android variants, desktop app."
    // A task path without a project ("check") would only select the root project's task here, so every project's
    // `check` (detekt incl. per-source-set tasks, lint, tests, SQLDelight migration verification) is listed explicitly.
    val modules = allprojects.filter { it.buildFile.exists() }
    dependsOn(modules.map { if (it == rootProject) ":check" else "${it.path}:check" })
    // app-shells AC-16/AC-17 (check*ManifestSecurity), AC-18, AC-19, AC-21 (all variants incl. R8 release + desktop).
    dependsOn(
        "koverXmlReport",
        "koverHtmlReport",
        ":app:android:assembleFullDebug",
        ":app:android:assembleFossDebug",
        ":app:android:assembleFullRelease",
        ":app:android:assembleFossRelease",
        // tv-performance AC-1/AC-5: the locally signed non-debuggable build and the profile generation build.
        ":app:android:assembleFossBenchmarkRelease",
        ":app:android:checkFossBenchmarkReleaseManifestSecurity",
        ":app:android:checkFullBenchmarkReleaseManifestSecurity",
        ":app:android:checkFossNonMinifiedReleaseManifestSecurity",
        ":app:android:checkFossBenchmarkReleaseNoGoogleServices",
        ":app:desktop:createDistributable",
        ":app:android:checkFullDebugManifestSecurity",
        ":app:android:checkFossDebugManifestSecurity",
        ":app:android:checkFullReleaseManifestSecurity",
        ":app:android:checkFossReleaseManifestSecurity",
        ":app:android:checkFossDependencies",
        ":app:android:checkNetworkSecurityConfig",
        // crash-reporting AC-17, AC-18, AC-22.
        ":app:android:checkFossDebugNoGoogleServices",
        ":app:android:checkFossReleaseNoGoogleServices",
        ":app:android:checkFullDependencies",
        ":app:android:checkNoFirebaseConfigCommitted",
    )
    dependsOn(checkNoPrivateKeys)
    dependsOn(checkWorkflows)
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
}
