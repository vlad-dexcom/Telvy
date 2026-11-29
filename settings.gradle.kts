pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "telvy"

include(":core:common")
include(":core:designsystem")
include(":core:resources")
include(":core:model")
include(":core:network")
include(":core:security")
include(":core:settings")
include(":core:database")
include(":core:testing")
include(":core:navigation")
include(":player:api")
include(":player:testing")
include(":data:auth-api")
include(":data:auth")
include(":data:updater-api")
include(":data:updater")
include(":feature:auth")
include(":feature:update")
include(":tools:detekt-rules")
include(":tools:update-signer")
include(":app:shared")
include(":app:android")
include(":app:desktop")
