plugins {
    alias(libs.plugins.telvy.kmp.library)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.common)
            implementation(libs.kotlinx.coroutines.core)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(libs.bouncycastle.bcprov)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.java.keyring)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
