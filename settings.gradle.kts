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
        // NewPipeExtractor (and its nanojson fork) are published only on JitPack. JitPack may serve nothing else, and
        // nothing from these groups may come from another repository (plan §3.10, youtube-newpipe AC-37).
        exclusiveContent {
            forRepository { maven("https://jitpack.io") { name = "JitPack" } }
            filter { includeGroupByRegex("com\\.github\\.TeamNewPipe(\\..*)?") }
        }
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
include(":data:youtube-api")
include(":data:youtube-newpipe")
include(":data:youtube-innertube")
include(":data:youtube-testing")
include(":core:ui")
include(":core:crash")
include(":player:api")
include(":player:testing")
include(":player:media3")
include(":data:auth-api")
include(":data:auth")
include(":data:updater-api")
include(":data:updater")
include(":data:thirdparty-api")
include(":data:sponsorblock")
include(":data:ryd")
include(":data:dearrow")
include(":data:thirdparty-testing")
include(":data:remote-api")
include(":data:remote")
include(":data:remote-testing")
include(":feature:auth")
include(":feature:update")
include(":feature:home")
include(":feature:search")
include(":feature:library")
include(":player:mpv")
include(":feature:video")
include(":feature:player-ui")
include(":feature:channel")
include(":feature:playlist")
include(":feature:settings")
include(":feature:remote")
include(":tools:detekt-rules")
include(":tools:update-signer")
include(":tools:release")
include(":app:shared")
include(":app:android")
include(":app:desktop")
// tv-performance §3.2: Baseline Profile producer for :app:android (instrumented, never part of an APK).
include(":baselineprofile")
