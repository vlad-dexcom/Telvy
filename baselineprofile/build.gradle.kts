plugins {
    alias(libs.plugins.telvy.android.test)
}

// tv-performance §3.2: Baseline/Startup Profile producer for :app:android. Generates from the foss build only (no
// Firebase, same app code); the consumer merges the result into app/android/src/main for both flavors.
android {
    namespace = "tv.telvy.baselineprofile"
    targetProjectPath = ":app:android"
    flavorDimensions += "distribution"
    productFlavors {
        create("foss") { dimension = "distribution" }
    }
}

baselineProfile {
    // A connected TV emulator (API 33+) or device; see docs/specs/tv-performance.md §3.2.
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
