import kotlin.test.Test
import kotlin.test.assertEquals

/** AC-15: the real-world-shaped fixture is valid and each rule fixture yields exactly that rule's violation. */
class ManifestSecurityRulesTest {
    private val valid = javaClass.getResource("/manifest/valid-foss-release.xml")!!.readText()
    private val appId = "tv.telvy.foss"

    private fun rules(xml: String, isRelease: Boolean = true, applicationId: String = appId): List<String> =
        ManifestSecurityRules.check(xml, applicationId, isRelease).map { it.rule }

    private fun String.replacing(old: String, new: String): String {
        check(old in this) { "fixture does not contain: $old" }
        return replace(old, new)
    }

    private fun String.addToApplication(xml: String) = replacing("</application>", "$xml\n</application>")

    @Test
    fun ac15ValidFixtureHasNoViolations() {
        assertEquals(emptyList(), rules(valid))
        assertEquals(emptyList(), rules(valid, isRelease = false))
    }

    @Test
    fun ac15ApplicationIdMustMatch() {
        assertEquals(listOf("applicationId"), rules(valid.replacing("package=\"tv.telvy.foss\"", "package=\"tv.telvy\"")))
    }

    @Test
    fun ac15BackupRule() {
        assertEquals(listOf("backup"), rules(valid.replacing("android:allowBackup=\"false\"", "android:allowBackup=\"true\"")))
        assertEquals(listOf("backup"), rules(valid.replacing("android:fullBackupContent=\"false\"", "")))
        assertEquals(
            listOf("backup"),
            rules(valid.replacing("android:dataExtractionRules=\"@xml/data_extraction_rules\"", "")),
        )
    }

    @Test
    fun ac15CleartextRule() {
        assertEquals(
            listOf("cleartext"),
            rules(valid.replacing("android:usesCleartextTraffic=\"false\"", "android:usesCleartextTraffic=\"true\"")),
        )
        assertEquals(
            listOf("cleartext"),
            rules(valid.replacing("android:networkSecurityConfig=\"@xml/network_security_config\"", "")),
        )
    }

    @Test
    fun ac15CleartextRuleRejectsOtherNetworkSecurityConfig() {
        // e.g. a build-type manifest using tools:replace to point at an unchecked file.
        val xml = valid.replacing("@xml/network_security_config", "@xml/dev_network_security_config")
        assertEquals(listOf("cleartext"), rules(xml))
    }

    @Test
    fun ac15LauncherRuleMissingLeanback() {
        val xml = valid.replacing("<category android:name=\"android.intent.category.LEANBACK_LAUNCHER\" />", "")
        assertEquals(listOf("launcher"), rules(xml))
    }

    @Test
    fun ac15LauncherRuleSecondLauncherOrWrongClass() {
        val second = valid.addToApplication(
            """
            <activity android:name="tv.telvy.OtherActivity" android:exported="false">
                <intent-filter>
                    <action android:name="android.intent.action.MAIN" />
                    <category android:name="android.intent.category.LAUNCHER" />
                </intent-filter>
            </activity>
            """,
        )
        assertEquals(listOf("launcher"), rules(second))
        val renamed = valid.replacing("android:name=\"tv.telvy.MainActivity\"", "android:name=\"tv.telvy.foss.MainActivity\"")
        assertEquals(listOf("launcher", "exported"), rules(renamed))
    }

    @Test
    fun ac15ExportedRuleExplicit() {
        val xml = valid.addToApplication("<receiver android:name=\"lib.Receiver\" android:exported=\"true\" />")
        assertEquals(listOf("exported"), rules(xml))
    }

    @Test
    fun ac15ExportedRuleFailsClosedOnNonLiteralBooleans() {
        for (value in listOf("TRUE", "True", "@bool/exported", "1")) {
            val xml = valid.addToApplication("<service android:name=\"lib.Service\" android:exported=\"$value\" />")
            assertEquals(listOf("exported"), rules(xml), value)
        }
    }

    @Test
    fun ac15ExportedRuleImplicitViaIntentFilter() {
        val xml = valid.addToApplication(
            """
            <service android:name="lib.Service">
                <intent-filter><action android:name="lib.ACTION" /></intent-filter>
            </service>
            """,
        )
        assertEquals(listOf("exported"), rules(xml))
        val notExported = xml.replacing("android:name=\"lib.Service\"", "android:name=\"lib.Service\" android:exported=\"false\"")
        assertEquals(emptyList(), rules(notExported))
    }

    @Test
    fun ac15ProviderRule() {
        val exported = valid.addToApplication(
            "<provider android:name=\"lib.Provider\" android:authorities=\"x\" android:exported=\"true\" />",
        )
        assertEquals(listOf("provider"), rules(exported))
        val grants = valid.addToApplication(
            "<provider android:name=\"lib.Provider\" android:authorities=\"x\" android:grantUriPermissions=\"true\" />",
        )
        assertEquals(listOf("provider"), rules(grants))
        for (value in listOf("TRUE", "@bool/grant")) {
            val lenient = valid.addToApplication(
                "<provider android:name=\"lib.Provider\" android:authorities=\"x\" android:grantUriPermissions=\"$value\" />",
            )
            assertEquals(listOf("provider"), rules(lenient), value)
        }
        val exportedUpper = valid.addToApplication(
            "<provider android:name=\"lib.Provider\" android:authorities=\"x\" android:exported=\"TRUE\" />",
        )
        assertEquals(listOf("provider"), rules(exportedUpper))
    }

    @Test
    fun ac15PermissionsRule() {
        val xml = valid.replacing(
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
            "<uses-permission android:name=\"android.permission.INTERNET\" />\n" +
                "<uses-permission android:name=\"android.permission.READ_EXTERNAL_STORAGE\" />",
        )
        assertEquals(listOf("permissions"), rules(xml))
        // The allow-list entry with {applicationId} is bound to this variant's ID.
        val foreign = valid.replace("tv.telvy.foss.DYNAMIC_RECEIVER", "tv.telvy.DYNAMIC_RECEIVER")
        assertEquals(listOf("permissions"), rules(foreign))
        for (tag in listOf("uses-permission-sdk-23", "uses-permission-sdk-m")) {
            val sdk = valid.addToApplication("").replacing(
                "<uses-permission android:name=\"android.permission.INTERNET\" />",
                "<uses-permission android:name=\"android.permission.INTERNET\" />\n" +
                    "<$tag android:name=\"android.permission.CAMERA\" />",
            )
            assertEquals(listOf("permissions"), rules(sdk), tag)
        }
    }

    /** updater AC-29: REQUEST_INSTALL_PACKAGES is allowed only for applicationId tv.telvy (full). */
    @Test
    fun updaterAc29InstallPermissionOnlyForFull() {
        val install = "<uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\" />"
        val receiver = "<receiver android:name=\"tv.telvy.data.updater.InstallStatusReceiver\" android:exported=\"false\" />"
        val foss = valid.replacing(
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
            "<uses-permission android:name=\"android.permission.INTERNET\" />\n$install",
        ).addToApplication(receiver)
        assertEquals(listOf("permissions"), rules(foss))
        // full also carries the Crashlytics opt-in meta-data (crash-reporting AC-9).
        val full = foss.replace("tv.telvy.foss", "tv.telvy").addToApplication(crashlyticsMetaData)
        assertEquals(emptyList(), rules(full, applicationId = "tv.telvy"))
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.RECORD_AUDIO",
                "tv.telvy.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                "android.permission.REQUEST_INSTALL_PACKAGES",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
                "android.permission.POST_NOTIFICATIONS",
            ),
            ManifestSecurityRules.allowedPermissions("tv.telvy"),
        )
        // An exported receiver would still be rejected.
        val exported = full.replace("InstallStatusReceiver\" android:exported=\"false\"", "InstallStatusReceiver\" android:exported=\"true\"")
        assertEquals(listOf("exported"), rules(exported, applicationId = "tv.telvy"))
    }

    @Test
    fun ac15FeaturesRule() {
        val xml = valid.replacing(
            "android:name=\"android.software.leanback\"\n        android:required=\"false\"",
            "android:name=\"android.software.leanback\"\n        android:required=\"true\"",
        )
        assertEquals(listOf("features"), rules(xml))
    }

    /** voice-search AC-24: RECORD_AUDIO needs the microphone feature with required="false". */
    @Test
    fun voiceAc24MicrophoneFeatureRule() {
        val microphone = "android:name=\"android.hardware.microphone\"\n        android:required=\"false\" />"
        val missing = valid.replacing("<uses-feature\n        $microphone", "")
        assertEquals(listOf("features"), rules(missing))
        val required = valid.replacing(microphone, microphone.replace("\"false\"", "\"true\""))
        assertEquals(listOf("features"), rules(required))
    }

    /** voice-search §3.7: RECORD_AUDIO is allowed in every flavor; any other new permission still is not. */
    @Test
    fun voiceRecordAudioIsAllowedEverywhere() {
        assertEquals(true, "android.permission.RECORD_AUDIO" in ManifestSecurityRules.allowedPermissions("tv.telvy.foss"))
        val camera = valid.replacing(
            "<uses-permission android:name=\"android.permission.RECORD_AUDIO\" />",
            "<uses-permission android:name=\"android.permission.RECORD_AUDIO\" />\n    <uses-permission android:name=\"android.permission.CAMERA\" />",
        )
        assertEquals(listOf("permissions"), rules(camera))
    }

    @Test
    fun ac15ReleaseRule() {
        val debuggable = valid.replacing("<application", "<application android:debuggable=\"true\"")
        assertEquals(listOf("release"), rules(debuggable))
        assertEquals(emptyList(), rules(debuggable, isRelease = false))
        val testOnly = valid.replacing("<application", "<application android:testOnly=\"true\"")
        assertEquals(listOf("release"), rules(testOnly))
        for (value in listOf("True", "TRUE", "@bool/debug")) {
            assertEquals(listOf("release"), rules(valid.replacing("<application", "<application android:debuggable=\"$value\"")))
            assertEquals(listOf("release"), rules(valid.replacing("<application", "<application android:testOnly=\"$value\"")))
        }
        assertEquals(emptyList(), rules(valid.replacing("<application", "<application android:debuggable=\"false\"")))
    }

    @Test
    fun ac15ProfileInstallReceiverAsShippedByAndroidXIsRejected() {
        // What androidx.profileinstaller merges in unless the app removes it (app-shells §7 decision 3).
        val xml = valid.addToApplication(
            """
            <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver"
                android:directBootAware="false" android:enabled="true" android:exported="true"
                android:permission="android.permission.DUMP">
                <intent-filter><action android:name="androidx.profileinstaller.action.INSTALL_PROFILE" /></intent-filter>
            </receiver>
            """,
        )
        assertEquals(listOf("exported", "removed"), rules(xml))
        // Even a non-exported copy must stay removed.
        val notExported = valid.addToApplication(
            "<receiver android:name=\"androidx.profileinstaller.ProfileInstallReceiver\" android:exported=\"false\" />",
        )
        assertEquals(listOf("removed"), rules(notExported))
    }

    /**
     * tv-performance AC-5: only the Baseline Profile generation build may keep the receiver, and only when it requires
     * android.permission.DUMP; every other component and every other build stays under the exported/removed rules.
     */
    @Test
    fun tvPerformanceAc5ProfileGenerationBuildAllowsOnlyTheDumpGuardedReceiver() {
        fun receiver(permission: String?) = valid.addToApplication(
            """
            <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" android:exported="true"
                ${permission?.let { "android:permission=\"$it\"" }.orEmpty()}>
                <intent-filter><action android:name="androidx.profileinstaller.action.SAVE_PROFILE" /></intent-filter>
            </receiver>
            """,
        )
        fun generation(xml: String) = ManifestSecurityRules.check(xml, appId, true, isProfileGeneration = true).map { it.rule }
        assertEquals(emptyList(), generation(receiver("android.permission.DUMP")))
        assertEquals(listOf("exported", "removed"), generation(receiver(null)))
        assertEquals(listOf("exported", "removed"), generation(receiver("android.permission.INTERNET")))
        assertEquals(listOf("exported", "removed"), rules(receiver("android.permission.DUMP")))
        val otherReceiver = valid.addToApplication(
            "<receiver android:name=\"tv.telvy.Other\" android:exported=\"true\" android:permission=\"android.permission.DUMP\" />",
        )
        assertEquals(listOf("exported"), generation(otherReceiver))
    }

    private val crashlyticsMetaData = """
        <meta-data android:name="firebase_crashlytics_collection_enabled" android:value="false" />
        <meta-data android:name="firebase_analytics_collection_deactivated" android:value="true" />
        <meta-data android:name="google_analytics_adid_collection_enabled" android:value="false" />
    """

    /** The foss fixture as a `full` manifest with Firebase merged in (all components exported="false"). */
    private val full = valid.replace("tv.telvy.foss", "tv.telvy").addToApplication(
        crashlyticsMetaData + """
        <provider android:name="com.google.firebase.provider.FirebaseInitProvider"
            android:authorities="tv.telvy.firebaseinitprovider" android:directBootAware="true"
            android:exported="false" android:initOrder="100" />
        <service android:name="com.google.firebase.components.ComponentDiscoveryService"
            android:directBootAware="true" android:exported="false" />
        <service android:name="com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService"
            android:exported="false" android:permission="android.permission.BIND_JOB_SERVICE" />
        <receiver android:name="com.google.android.datatransport.runtime.scheduling.jobscheduling.AlarmManagerSchedulerBroadcastReceiver"
            android:exported="false" />
        """,
    ).replacing(
        "<uses-permission android:name=\"android.permission.INTERNET\" />",
        "<uses-permission android:name=\"android.permission.INTERNET\" />\n" +
            "<uses-permission android:name=\"android.permission.ACCESS_NETWORK_STATE\" />",
    )

    /**
     * crash-reporting AC-19 as amended by remote-control AC-57: ACCESS_NETWORK_STATE passes for full (with Firebase
     * merged) and for foss; any other new permission still fails in both.
     */
    @Test
    fun crashAc19NetworkStatePermissionPassesInEveryVariantOthersFail() {
        assertEquals(emptyList(), rules(full, applicationId = "tv.telvy"))
        assertEquals(emptyList(), rules(full, isRelease = false, applicationId = "tv.telvy"))
        val fossWithPermission = valid.replacing(
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
            "<uses-permission android:name=\"android.permission.INTERNET\" />\n" +
                "<uses-permission android:name=\"android.permission.ACCESS_NETWORK_STATE\" />",
        )
        assertEquals(emptyList(), rules(fossWithPermission))
        val fossOther = fossWithPermission.replacing(
            "android.permission.ACCESS_NETWORK_STATE\" />",
            "android.permission.ACCESS_NETWORK_STATE\" />\n<uses-permission android:name=\"android.permission.WAKE_LOCK\" />",
        )
        assertEquals(listOf("permissions"), rules(fossOther))
        // Any other new permission still fails for full.
        val other = full.replacing(
            "android.permission.ACCESS_NETWORK_STATE\" />",
            "android.permission.ACCESS_NETWORK_STATE\" />\n<uses-permission android:name=\"android.permission.WAKE_LOCK\" />",
        )
        assertEquals(listOf("permissions"), rules(other, applicationId = "tv.telvy"))
    }

    /** crash-reporting AC-19: a Firebase component that is exported still fails in full. */
    @Test
    fun crashAc19ExportedFirebaseComponentFails() {
        val exported = full.replacing(
            "android:directBootAware=\"true\" android:exported=\"false\" />",
            "android:directBootAware=\"true\" android:exported=\"true\" />",
        )
        assertEquals(listOf("exported"), rules(exported, applicationId = "tv.telvy"))
    }

    /** crash-reporting AC-9: the full merged manifest must keep Crashlytics collection off by default. */
    @Test
    fun crashAc9FullRequiresCrashlyticsOptInMetaData() {
        val enabled = full.replacing(
            "firebase_crashlytics_collection_enabled\" android:value=\"false\"",
            "firebase_crashlytics_collection_enabled\" android:value=\"true\"",
        )
        assertEquals(listOf("crashlytics"), rules(enabled, applicationId = "tv.telvy"))
        val missing = full.replacing(crashlyticsMetaData, "")
        assertEquals(listOf("crashlytics", "crashlytics", "crashlytics"), rules(missing, applicationId = "tv.telvy"))
        // foss has no such requirement (it has no Firebase at all).
        assertEquals(emptyList(), rules(valid))
    }

    private val searchActivityOpen = "<activity\n            android:name=\"tv.telvy.ExternalSearchActivity\""
    private val searchFilter = "<category android:name=\"android.intent.category.DEFAULT\" />"
    private val provider = "android:name=\"tv.telvy.GlobalSearchProvider\""

    /** voice-search AC-24: the §3.5 manifest (trampoline + GLOBAL_SEARCH provider) is valid for foss and full. */
    @Test
    fun voiceSearchAc24ValidFixtureHasTrampolineAndProvider() {
        assertEquals(emptyList(), rules(valid))
        assertEquals(emptyList(), rules(full, applicationId = "tv.telvy"))
        assertEquals(true, "tv.telvy.globalsearch\"" in full)
    }

    /** voice-search AC-24: every other shape of the provider is a `provider` violation. */
    @Test
    fun voiceSearchAc24ProviderShapes() {
        val permission = "android:permission=\"android.permission.GLOBAL_SEARCH\""
        val cases = mapOf(
            "no permission" to valid.replacing(permission, ""),
            "readPermission" to valid.replacing(permission, "$permission android:readPermission=\"x.READ\""),
            "writePermission" to valid.replacing(permission, "$permission android:writePermission=\"x.WRITE\""),
            "other permission" to valid.replacing(permission, "android:permission=\"android.permission.INTERNET\""),
            "grants" to valid.replacing("android:grantUriPermissions=\"false\"", "android:grantUriPermissions=\"true\""),
            "path-permission" to valid.replacing(
                "$permission />",
                "$permission>\n<path-permission android:pathPrefix=\"/\" android:readPermission=\"x.READ\" />\n</provider>",
            ),
            "grant-uri-permission" to valid.replacing(
                "$permission />",
                "$permission>\n<grant-uri-permission android:pathPrefix=\"/\" />\n</provider>",
            ),
            "authority" to valid.replacing("tv.telvy.foss.globalsearch", "tv.telvy.search"),
            "other variant's authority" to valid.replacing("tv.telvy.foss.globalsearch", "tv.telvy.globalsearch"),
            "second exported provider" to valid.addToApplication(
                "<provider android:name=\"lib.Provider\" android:authorities=\"x\" android:exported=\"true\" " +
                    "$permission />",
            ),
            "provider declared twice" to valid.addToApplication(
                "<provider $provider android:authorities=\"tv.telvy.foss.globalsearch\" android:exported=\"true\" " +
                    "$permission />",
            ),
            "renamed" to valid.replacing(provider, "android:name=\"tv.telvy.OtherProvider\""),
        )
        cases.forEach { (case, xml) -> assertEquals(listOf("provider"), rules(xml), case) }
        // Not exported, the provider needs no permission (general rules only).
        val notExported = valid.replacing("android:exported=\"true\"\n            android:grantUriPermissions", "android:exported=\"false\"\n            android:grantUriPermissions")
            .replacing(permission, "")
        assertEquals(emptyList(), rules(notExported))
    }

    /** voice-search AC-24: every other shape of the trampoline, and any other exported activity, is `exported`. */
    @Test
    fun voiceSearchAc24ExternalSearchActivityShapes() {
        val cases = mapOf(
            "data" to valid.replacing(searchFilter, "$searchFilter\n<data android:scheme=\"telvy\" />"),
            "browsable" to valid.replacing(
                searchFilter,
                "$searchFilter\n<category android:name=\"android.intent.category.BROWSABLE\" />",
            ),
            "extra action" to valid.replacing(
                searchFilter,
                "$searchFilter\n<action android:name=\"android.intent.action.VIEW\" />",
            ),
            "gms search action" to valid.replacing(
                "android.intent.action.SEARCH",
                "com.google.android.gms.actions.SEARCH_ACTION",
            ),
            "no category" to valid.replacing(searchFilter, ""),
            "no theme" to valid.replacing("android:theme=\"@android:style/Theme.NoDisplay\"", ""),
            "other theme" to valid.replacing("@android:style/Theme.NoDisplay", "@style/Theme.Telvy"),
            "second filter" to valid.replacing(
                "</intent-filter>\n\n            <meta-data",
                "</intent-filter>\n<intent-filter><action android:name=\"android.intent.action.SEARCH\" />" +
                    "$searchFilter</intent-filter>\n            <meta-data",
            ),
            "another exported activity" to valid.addToApplication(
                """
                <activity android:name="tv.telvy.OtherSearchActivity" android:exported="true"
                    android:theme="@android:style/Theme.NoDisplay">
                    <intent-filter>
                        <action android:name="android.intent.action.SEARCH" />
                        <category android:name="android.intent.category.DEFAULT" />
                    </intent-filter>
                </activity>
                """,
            ),
            "alias" to valid.addToApplication(
                """
                <activity-alias android:name="tv.telvy.ExternalSearchActivity" android:exported="true"
                    android:targetActivity="tv.telvy.MainActivity" android:theme="@android:style/Theme.NoDisplay">
                    <intent-filter>
                        <action android:name="android.intent.action.SEARCH" />
                        <category android:name="android.intent.category.DEFAULT" />
                    </intent-filter>
                </activity-alias>
                """,
            ),
        )
        cases.forEach { (case, xml) -> assertEquals(listOf("exported"), rules(xml), case) }
        assertEquals(true, searchActivityOpen in valid)
    }

    /**
     * remote-control AC-57 as amended by remote-sender AC-S57: the three remote-control permissions and the sender's
     * FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE and POST_NOTIFICATIONS pass in every variant; another
     * foreground service type, a wake lock or a boot receiver permission still fails.
     */
    @Test
    fun remoteControlAc57RemotePermissionsOnly() {
        val remote = listOf(
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
        )
        fun with(permissions: List<String>) = valid.replacing(
            "<uses-permission android:name=\"android.permission.INTERNET\" />",
            (listOf("android.permission.INTERNET") + permissions)
                .joinToString("\n") { "<uses-permission android:name=\"$it\" />" },
        )
        assertEquals(emptyList(), rules(with(remote)))
        assertEquals(emptyList(), rules(with(remote), isRelease = false))
        listOf(
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.WAKE_LOCK",
            "android.permission.RECEIVE_BOOT_COMPLETED",
        ).forEach { assertEquals(listOf("permissions"), rules(with(remote + it)), it) }
    }

    /** remote-sender AC-S57: RemoteSenderService only non-exported, without filter, of type connectedDevice. */
    @Test
    fun senderAcS57ForegroundServiceShape() {
        val service = "android:foregroundServiceType=\"connectedDevice\" />"
        assertEquals(
            listOf("service"),
            rules(valid.replacing(service, "android:foregroundServiceType=\"mediaPlayback\" />")),
        )
        assertEquals(
            listOf("service"),
            rules(valid.replacing(service, "android:foregroundServiceType=\"connectedDevice|mediaPlayback\" />")),
        )
        assertEquals(
            listOf("service"),
            rules(
                valid.replacing(
                    service,
                    "android:foregroundServiceType=\"connectedDevice\">" +
                        "<intent-filter><action android:name=\"x.y\" /></intent-filter></service>",
                ),
            ),
        )
        assertEquals(
            listOf("exported", "service"),
            rules(valid.replacing("android:exported=\"false\"\n            android:foregroundServiceType", "android:exported=\"true\"\n            android:foregroundServiceType")),
        )
        assertEquals(
            listOf("service"),
            rules(
                valid.addToApplication(
                    "<service android:name=\"com.example.Other\" android:exported=\"false\" " +
                        "android:foregroundServiceType=\"dataSync\" />",
                ),
            ),
        )
    }
}
