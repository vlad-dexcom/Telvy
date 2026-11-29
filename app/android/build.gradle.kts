plugins {
    alias(libs.plugins.telvy.android.application)
}

android {
    defaultConfig {
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation(projects.core.common)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
}
