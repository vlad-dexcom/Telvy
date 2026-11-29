plugins {
    base
    alias(libs.plugins.telvy.detekt)
    alias(libs.plugins.telvy.kover)
}

// Mandatory local gate before publishing a PR (there is no CI). Every dependency resolved here is
// checked against gradle/verification-metadata.xml, so this also enforces dependency verification.
tasks.register("prePr") {
    group = "verification"
    description = "Runs every pre-PR check: detekt/ktlint, lint, tests, Kover, all Android variants, desktop app."
    dependsOn(
        "check",
        "koverXmlReport",
        "koverHtmlReport",
        ":app:android:assembleFullDebug",
        ":app:android:assembleFossDebug",
        ":app:android:assembleFullRelease",
        ":app:android:assembleFossRelease",
        ":app:desktop:createDistributable",
    )
}
