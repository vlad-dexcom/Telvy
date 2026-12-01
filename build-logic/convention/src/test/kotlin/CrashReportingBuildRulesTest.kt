import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** crash-reporting build checks: pure functions with passing and failing fixtures. */
class CrashReportingBuildRulesTest {
    private val crashlyticsClasspath = listOf(
        "com.google.firebase:firebase-crashlytics:21.1.0",
        "com.google.firebase:firebase-sessions:4.0.2",
        "com.google.firebase:firebase-installations:20.0.0",
        "com.google.firebase:firebase-datatransport:21.0.0",
        "com.google.android.datatransport:transport-backend-cct:5.0.0",
        "com.google.android.gms:play-services-basement:18.9.0",
        "com.google.firebase:firebase-config-interop:17.0.0",
        "com.google.firebase:firebase-measurement-connector:20.0.1",
        "project :core:crash",
    )

    /** AC-17: the real Crashlytics graph passes; each forbidden `full` artifact fails. */
    @Test
    fun ac17FullDependencies() {
        assertEquals(emptyList(), FullDependencyRules.violations(crashlyticsClasspath))
        listOf(
            "com.google.firebase:firebase-analytics:23.0.0",
            "com.google.firebase:firebase-analytics-ktx:22.0.0",
            "com.google.firebase:firebase-measurement:1.0",
            "com.google.android.gms:play-services-measurement:23.0.0",
            "com.google.android.gms:play-services-measurement-api:23.0.0",
            "com.google.android.gms:play-services-ads-identifier:18.2.0",
            "com.google.firebase:firebase-crashlytics-ndk:20.0.0",
            "com.google.firebase:firebase-perf:22.0.0",
            "com.google.firebase:firebase-perf-ktx:21.0.0",
            "com.google.firebase:firebase-config:23.0.0",
            "com.google.firebase:firebase-config-ktx:22.0.0",
        ).forEach { forbidden ->
            assertEquals(listOf(forbidden), FullDependencyRules.violations(crashlyticsClasspath + forbidden), forbidden)
        }
    }

    /**
     * AC-18: every listed foss configuration is checked; a forbidden group only in fossDebugCompileClasspath fails.
     * tv-performance AC-4: the locally signed `fossBenchmarkRelease` is checked too.
     */
    @Test
    fun ac18FossDependenciesCoverEveryConfiguration() {
        assertEquals(
            setOf(
                "fossDebugRuntimeClasspath", "fossDebugCompileClasspath",
                "fossReleaseRuntimeClasspath", "fossReleaseCompileClasspath",
                "fossBenchmarkReleaseRuntimeClasspath", "fossBenchmarkReleaseCompileClasspath",
                "fossDebugUnitTestRuntimeClasspath", "fossDebugAndroidTestRuntimeClasspath",
            ),
            FossDependencyRules.Configurations.toSet(),
        )
        // Fail closed: every listed configuration except androidTest must exist.
        val all = FossDependencyRules.Configurations
        assertEquals(emptyList(), FossDependencyRules.missingConfigurations(all))
        assertEquals(emptyList(), FossDependencyRules.missingConfigurations(all - "fossDebugAndroidTestRuntimeClasspath"))
        assertEquals(
            listOf("fossDebugCompileClasspath"),
            FossDependencyRules.missingConfigurations(all - "fossDebugCompileClasspath"),
        )
        val clean = listOf("androidx.core:core:1.17.0", "project :core:crash")
        val graphs = FossDependencyRules.Configurations.associateWith { clean }
        assertEquals(emptyList(), FossDependencyRules.violations(graphs))
        val compileOnly = graphs + ("fossDebugCompileClasspath" to clean + "com.google.firebase:firebase-common:23.0.0")
        assertEquals(
            listOf("fossDebugCompileClasspath: com.google.firebase:firebase-common:23.0.0"),
            FossDependencyRules.violations(compileOnly),
        )
        // updater AC-28 still holds per configuration: project :data:updater fails, the API module does not.
        val updater = graphs + ("fossReleaseRuntimeClasspath" to clean + "project :data:updater" + "project :data:updater-api")
        assertEquals(listOf("fossReleaseRuntimeClasspath: :data:updater"), FossDependencyRules.violations(updater))
    }

    private val fossManifest = javaClass.getResource("/manifest/valid-foss-release.xml")!!.readText()
    private val cleanSymbols = "int string app_name 0x7f010000\nint xml network_security_config 0x7f020000\n"

    /** AC-18: the real-shaped foss inputs pass. */
    @Test
    fun ac18FossArtifactsCleanInputsPass() {
        assertEquals(emptyList(), FossArtifactRules.violations("fossRelease", fossManifest, cleanSymbols, emptyList()))
    }

    /** AC-18: a Firebase provider (or GMS/datatransport component or meta-data) in the manifest fails. */
    @Test
    fun ac18FossArtifactsFirebaseProviderFails() {
        val provider = fossManifest.replace(
            "</application>",
            """<provider android:name="com.google.firebase.provider.FirebaseInitProvider"
                android:authorities="tv.telvy.foss.firebaseinitprovider" android:exported="false" /></application>""",
        )
        assertEquals(
            listOf("manifest: provider com.google.firebase.provider.FirebaseInitProvider"),
            FossArtifactRules.manifestViolations(provider),
        )
        val metaData = fossManifest.replace(
            "</application>",
            """<service android:name="com.google.android.datatransport.runtime.backends.TransportBackendDiscovery"
                android:exported="false"><meta-data android:name="com.google.android.gms.version" android:value="1" />
                </service></application>""",
        )
        assertEquals(2, FossArtifactRules.manifestViolations(metaData).size)
    }

    /** AC-18: google_app_id and the Crashlytics mapping-id resource fail. */
    @Test
    fun ac18FossArtifactsGoogleResourcesFail() {
        assertEquals(
            listOf("resource: google_app_id"),
            FossArtifactRules.resourceViolations(cleanSymbols + "int string google_app_id 0x7f030001\n"),
        )
        assertEquals(
            listOf("resource: com.google.firebase.crashlytics.mapping_file_id"),
            FossArtifactRules.resourceViolations(
                cleanSymbols + "int string com_google_firebase_crashlytics_mapping_file_id 0x7f030002\n",
            ),
        )
        assertEquals(
            listOf("resource: com.crashlytics.android.build_id"),
            FossArtifactRules.resourceViolations("int string com_crashlytics_android_build_id 0x7f030003"),
        )
    }

    /** AC-18: an enabled processFossReleaseGoogleServices (or Crashlytics) task fails; other variants are ignored. */
    @Test
    fun ac18FossArtifactsEnabledTaskFails() {
        assertEquals(
            listOf("task: processFossReleaseGoogleServices is enabled"),
            FossArtifactRules.taskViolations(
                "fossRelease",
                listOf("processFossReleaseGoogleServices", "processFullReleaseGoogleServices", "assembleFossRelease"),
            ),
        )
        assertTrue(FossArtifactRules.isFirebaseTaskOf("fossRelease", "injectCrashlyticsMappingFileIdFossRelease"))
        assertTrue(!FossArtifactRules.isFirebaseTaskOf("fossDebug", "injectCrashlyticsMappingFileIdFossRelease"))
        // The check task itself must never be disabled by the rule.
        assertTrue(!FossArtifactRules.isFirebaseTaskOf("fossDebug", "checkFossDebugNoGoogleServices"))
    }

    /** AC-22: a tracked google-services.json / GoogleService-Info.plist fails; .gitignore lists both. */
    @Test
    fun ac22NoFirebaseConfigCommitted() {
        val tracked = listOf("README.md", "app/android/build.gradle.kts", "build-logic/x/google-services.fake.json")
        assertEquals(emptyList(), FirebaseConfigRules.committedConfigs(tracked))
        assertEquals(
            listOf("app/android/google-services.json", "ios/GoogleService-Info.plist"),
            FirebaseConfigRules.committedConfigs(
                tracked + "app/android/google-services.json" + "ios/GoogleService-Info.plist",
            ),
        )
        // Fail closed when git cannot list the tracked files.
        assertEquals(null, FirebaseConfigRules.gitProblem(0, tracked))
        assertTrue(FirebaseConfigRules.gitProblem(128, emptyList())!!.contains("exit 128"))
        assertTrue(FirebaseConfigRules.gitProblem(0, emptyList())!!.contains("no files"))
        val gitignore = File("../../.gitignore").readLines()
        assertTrue("google-services.json" in gitignore && "GoogleService-Info.plist" in gitignore)
    }

    /** AC-14: :core:crash may not resolve :core:network, Ktor or OkHttp. */
    @Test
    fun ac14NoNetworkDependencies() {
        val clean = listOf("project :core:common", "project :core:settings", "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        assertEquals(emptyList(), NoNetworkDependencyRules.violations(clean))
        listOf("project :core:network", "io.ktor:ktor-client-core:3.6.2", "com.squareup.okhttp3:okhttp:5.5.1").forEach {
            assertEquals(listOf(it), NoNetworkDependencyRules.violations(clean + it))
        }
    }
}
