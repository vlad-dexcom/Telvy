import kotlin.test.Test
import kotlin.test.assertEquals

/** AC-18: the foss guard passes for open-source coordinates and fails for every forbidden group. */
class FossDependencyRulesTest {
    private val allowed = listOf(
        "androidx.core:core:1.17.0",
        "com.google.guava:listenablefuture:1.0",
        "com.google.errorprone:error_prone_annotations:2.36.0",
        "io.insert-koin:koin-core:4.2.2",
    )

    @Test
    fun ac18OpenSourceCoordinatesPass() {
        assertEquals(emptyList(), FossDependencyRules.violations(allowed))
    }

    @Test
    fun ac18ForbiddenGroupsFail() {
        val forbidden = listOf(
            "com.google.firebase:firebase-crashlytics:20.0.0",
            "com.google.firebase.crashlytics:something:1.0",
            "com.google.android.gms:play-services-base:18.7.0",
            "com.google.android.play:core:1.10.3",
            "com.google.mlkit:barcode-scanning:17.3.0",
            "com.google.android.datatransport:transport-api:4.0.0",
            "com.crashlytics.sdk.android:crashlytics:2.10.1",
            "io.fabric.sdk.android:fabric:1.4.8",
        )
        assertEquals(forbidden.sorted(), FossDependencyRules.violations(allowed + forbidden))
        // Prefix match is on whole group segments only.
        assertEquals(emptyList(), FossDependencyRules.violations(listOf("com.google.firebasex:lib:1.0")))
    }

    /** updater AC-28: `:data:updater` must never reach foss; the API module may. */
    @Test
    fun updaterAc28FossMustNotContainUpdater() {
        assertEquals(listOf(":data:updater"), FossDependencyRules.projectViolations(listOf(":app:shared", ":data:updater")))
        assertEquals(emptyList(), FossDependencyRules.projectViolations(listOf(":data:updater-api", ":feature:update")))
    }
}
