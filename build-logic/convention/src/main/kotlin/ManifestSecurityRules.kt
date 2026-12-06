import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Security rules for a merged Android manifest (plan §3.4, §3.5, §3.11; app-shells spec §3.5).
 * Pure function over the XML text, so it is unit-tested with fixture manifests.
 */
object ManifestSecurityRules {
    data class Violation(val rule: String, val message: String)

    const val LAUNCHER_ACTIVITY = "tv.telvy.MainActivity"

    /** applicationId of the `full` flavor (Crashlytics, self-update); `foss` is `tv.telvy.foss`. */
    const val FULL_APPLICATION_ID = "tv.telvy"

    /**
     * Every permission the app may request, with the reason. Adding a permission is a security review item: extend
     * this map (one entry, with its justification) in the PR that needs it. `{applicationId}` is replaced per variant.
     */
    val AllowedPermissions: Map<String, String> = mapOf(
        "android.permission.INTERNET" to "YouTube and third-party APIs over HTTPS",
        "android.permission.RECORD_AUDIO" to "voice search, requested on demand (voice-search §3.7)",
        "{applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" to
            "signature permission added by AndroidX core for non-exported dynamic receivers",
        // remote-control §3.6, AC-57 (all normal protection level): LAN interface selection and network changes,
        // and the Wi-Fi multicast lock held only while DIAL discovery runs. Also used by Firebase in full.
        "android.permission.ACCESS_NETWORK_STATE" to "remote control: default-network callback (remote-control §3.6)",
        "android.permission.ACCESS_WIFI_STATE" to "remote control: Wi-Fi multicast lock (remote-control §3.6)",
        "android.permission.CHANGE_WIFI_MULTICAST_STATE" to
            "remote control: SSDP multicast while DIAL discovery runs (remote-control §3.6)",
        // remote-sender §3.13, AC-S57 (remote-control AC-57 as amended): the phone sender's background control.
        "android.permission.FOREGROUND_SERVICE" to "phone remote: RemoteSenderService (normal, remote-sender §3.13)",
        "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" to
            "phone remote: connectedDevice type of RemoteSenderService (normal, remote-sender §3.13)",
        "android.permission.POST_NOTIFICATIONS" to
            "phone remote: TV controls in a notification, asked once at the first connection (remote-sender §3.13)",
    )

    /**
     * Permissions allowed only for one applicationId (i.e. one flavor: `tv.telvy` = full, `tv.telvy.foss` = foss), in
     * addition to [AllowedPermissions]. Flavor-only permissions are added here, one entry with its justification.
     */
    val ApplicationIdPermissions: Map<String, Map<String, String>> = mapOf(
        FULL_APPLICATION_ID to mapOf(
            "android.permission.REQUEST_INSTALL_PACKAGES" to "self-update of the full flavor via PackageInstaller",
        ),
    )

    /** Every permission [applicationId] may request: [AllowedPermissions] + its [ApplicationIdPermissions]. */
    fun allowedPermissions(applicationId: String): Set<String> =
        AllowedPermissions.keys.map { it.replace("{applicationId}", applicationId) }.toSet() +
            ApplicationIdPermissions[applicationId].orEmpty().keys

    /**
     * `meta-data` the `full` merged manifest must carry so Crashlytics is opt-in and Analytics/ad ID stay off
     * (crash-reporting §3.3, AC-9).
     */
    val FullRequiredMetaData: Map<String, String> = mapOf(
        "firebase_crashlytics_collection_enabled" to "false",
        "firebase_analytics_collection_deactivated" to "true",
        "google_analytics_adid_collection_enabled" to "false",
    )

    /**
     * Library components that must be removed with `tools:node="remove"` even if a library update stops exporting
     * them, so their absence from every merged manifest is asserted explicitly.
     */
    val RemovedComponents: Map<String, String> = mapOf(
        "androidx.profileinstaller.ProfileInstallReceiver" to
            "exported by default (DUMP permission); app-shells §7 decision 3",
        "androidx.media3.session.BluetoothValidationActivity" to
            "exported by media3-session for a MediaSessionService; Telvy's session is activity-scoped (features-public)",
    )

    /**
     * tv-performance §3.2/§5: the only [RemovedComponents] entry allowed back, and only in the Baseline Profile
     * generation build (`nonMinifiedRelease`, installed by `:baselineprofile` on an emulator, never distributed):
     * Macrobenchmark flushes ART profiles through it. It must require [PROFILE_RECEIVER_PERMISSION].
     */
    const val PROFILE_INSTALL_RECEIVER = "androidx.profileinstaller.ProfileInstallReceiver"
    const val PROFILE_RECEIVER_PERMISSION = "android.permission.DUMP"

    const val NETWORK_SECURITY_CONFIG = "@xml/network_security_config"

    /**
     * remote-sender §3.13 (AC-S57): the only foreground service, non-exported (`exported` rule), without intent
     * filter, of type [SENDER_SERVICE_TYPE] only.
     */
    const val SENDER_SERVICE = "tv.telvy.app.RemoteSenderService"
    const val SENDER_SERVICE_TYPE = "connectedDevice"

    /**
     * voice-search §3.7: the searchable activity, a display-less trampoline. The only exported activity besides the
     * launcher, and only with exactly one `SEARCH` + `DEFAULT` intent filter (no `<data>`, not `BROWSABLE`) and
     * [NO_DISPLAY_THEME].
     */
    const val EXTERNAL_SEARCH_ACTIVITY = "tv.telvy.ExternalSearchActivity"
    const val NO_DISPLAY_THEME = "@android:style/Theme.NoDisplay"

    /**
     * voice-search §3.7: the only exported provider, readable only by holders of [GLOBAL_SEARCH_PERMISSION]
     * (`signature|privileged`), with authority `<applicationId>.globalsearch` and no URI grants.
     */
    const val GLOBAL_SEARCH_PROVIDER = "tv.telvy.GlobalSearchProvider"
    const val GLOBAL_SEARCH_PERMISSION = "android.permission.GLOBAL_SEARCH"
    const val GLOBAL_SEARCH_AUTHORITY_SUFFIX = ".globalsearch"

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val ACTION_MAIN = "android.intent.action.MAIN"
    private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
    private const val CATEGORY_LEANBACK = "android.intent.category.LEANBACK_LAUNCHER"
    private const val ACTION_SEARCH = "android.intent.action.SEARCH"
    private const val CATEGORY_DEFAULT = "android.intent.category.DEFAULT"
    private val COMPONENTS = listOf("activity", "activity-alias", "service", "receiver", "provider")

    fun check(
        mergedManifestXml: String,
        applicationId: String,
        isRelease: Boolean,
        isProfileGeneration: Boolean = false,
    ): List<Violation> {
        val manifest = parse(mergedManifestXml).documentElement
        val application = manifest.children("application").singleOrNull()
            ?: return listOf(Violation("application", "expected exactly one <application>"))
        return buildList {
            checkApplicationId(manifest, applicationId)
            checkBackup(application)
            checkCleartext(application)
            checkLauncher(application)
            checkExported(application, isProfileGeneration)
            checkProviders(application, applicationId)
            checkRemoved(application, isProfileGeneration)
            checkForegroundServices(application)
            checkPermissions(manifest, applicationId)
            checkFeatures(manifest)
            if (applicationId == FULL_APPLICATION_ID) checkCrashlyticsOptIn(application)
            if (isRelease) checkRelease(application)
        }
    }

    private fun MutableList<Violation>.checkApplicationId(manifest: Element, applicationId: String) {
        val pkg = manifest.getAttribute("package")
        if (pkg != applicationId) add(Violation("applicationId", "package is '$pkg', expected '$applicationId'"))
    }

    private fun MutableList<Violation>.checkBackup(application: Element) {
        if (application.android("allowBackup") != "false") add(Violation("backup", "allowBackup must be false"))
        if (application.android("fullBackupContent") != "false") {
            add(Violation("backup", "fullBackupContent must be false"))
        }
        if (application.android("dataExtractionRules").isNullOrEmpty()) {
            add(Violation("backup", "dataExtractionRules must be set"))
        }
    }

    private fun MutableList<Violation>.checkCleartext(application: Element) {
        if (application.android("usesCleartextTraffic") != "false") {
            add(Violation("cleartext", "usesCleartextTraffic must be false"))
        }
        // Pinned to the one file checkNetworkSecurityConfig verifies, so a build-type/flavor manifest cannot point
        // the app at a differently named (unchecked) config.
        val config = application.android("networkSecurityConfig")
        if (config != NETWORK_SECURITY_CONFIG) {
            add(Violation("cleartext", "networkSecurityConfig must be $NETWORK_SECURITY_CONFIG, was $config"))
        }
    }

    private fun MutableList<Violation>.checkLauncher(application: Element) {
        val candidates = application.children("activity", "activity-alias").filter { component ->
            component.children("intent-filter").any { filter ->
                ACTION_MAIN in filter.names("action") &&
                    filter.names("category").any { it == CATEGORY_LAUNCHER || it == CATEGORY_LEANBACK }
            }
        }
        val complete = candidates.filter { component ->
            component.children("intent-filter").any { filter ->
                ACTION_MAIN in filter.names("action") &&
                    filter.names("category").containsAll(listOf(CATEGORY_LAUNCHER, CATEGORY_LEANBACK))
            }
        }
        val launcher = complete.singleOrNull()
        when {
            candidates.size != 1 || launcher == null -> add(
                Violation(
                    "launcher",
                    "expected exactly one activity with MAIN + LAUNCHER + LEANBACK_LAUNCHER, found " +
                        candidates.joinToString { it.android("name").orEmpty() }.ifEmpty { "none" },
                ),
            )
            launcher.tagName != "activity" || launcher.android("name") != LAUNCHER_ACTIVITY ->
                add(Violation("launcher", "launcher must be $LAUNCHER_ACTIVITY, was ${launcher.android("name")}"))
        }
    }

    /**
     * The launcher activity (checked by `launcher`) and a correctly shaped [EXTERNAL_SEARCH_ACTIVITY] are the only
     * allowed exceptions; providers: `provider` rule.
     */
    private fun MutableList<Violation>.checkExported(application: Element, isProfileGeneration: Boolean) {
        application.children(*COMPONENTS.toTypedArray())
            .filter { it.tagName != "provider" && !it.isLauncherActivity() && it.isExported() }
            .filterNot { isProfileGeneration && it.isGuardedProfileReceiver() }
            .forEach { component ->
                when (component.isExternalSearchActivity()) {
                    true -> externalSearchActivityProblem(component)?.let {
                        add(Violation("exported", "activity $EXTERNAL_SEARCH_ACTIVITY $it"))
                    }
                    false -> add(Violation("exported", "${component.tagName} ${component.android("name")} is exported"))
                }
            }
    }

    private fun externalSearchActivityProblem(activity: Element): String? {
        val filter = activity.children("intent-filter").singleOrNull()
            ?: return "must have exactly one intent filter"
        return when {
            activity.android("theme") != NO_DISPLAY_THEME -> "must use $NO_DISPLAY_THEME"
            filter.names("action") != listOf(ACTION_SEARCH) -> "may only accept $ACTION_SEARCH"
            filter.names("category") != listOf(CATEGORY_DEFAULT) -> "may only have category $CATEGORY_DEFAULT"
            filter.children("data").isNotEmpty() -> "must not declare <data>"
            filter.childElements().any { it.tagName !in setOf("action", "category") } -> "has an unexpected filter element"
            else -> null
        }
    }

    private fun MutableList<Violation>.checkProviders(application: Element, applicationId: String) {
        val exported = application.children("provider").filter { it.isExported() }
        for (provider in application.children("provider")) {
            val name = provider.android("name")
            if (provider.isNotFalse("grantUriPermissions") && provider.android("exported") != "false") {
                add(Violation("provider", "provider $name grants URI permissions without exported=\"false\""))
            }
        }
        exported.forEachIndexed { index, provider ->
            val name = provider.android("name")
            val problem = when {
                name != GLOBAL_SEARCH_PROVIDER -> "is exported"
                index != exported.indexOfFirst { it.android("name") == GLOBAL_SEARCH_PROVIDER } -> "is declared twice"
                else -> globalSearchProviderProblem(provider, applicationId)
            }
            problem?.let { add(Violation("provider", "provider $name $it")) }
        }
    }

    private fun globalSearchProviderProblem(provider: Element, applicationId: String): String? = when {
        provider.android("permission") != GLOBAL_SEARCH_PERMISSION -> "must require $GLOBAL_SEARCH_PERMISSION"
        provider.android("readPermission") != null || provider.android("writePermission") != null ->
            "must not set readPermission/writePermission (they override $GLOBAL_SEARCH_PERMISSION)"
        // grantUriPermissions != "false" is reported by the general check above.
        provider.children("grant-uri-permission", "path-permission").isNotEmpty() ->
            "must not declare <grant-uri-permission> or <path-permission>"
        provider.android("authorities") != applicationId + GLOBAL_SEARCH_AUTHORITY_SUFFIX ->
            "authority must be $applicationId$GLOBAL_SEARCH_AUTHORITY_SUFFIX"
        else -> null
    }

    private fun MutableList<Violation>.checkRemoved(application: Element, isProfileGeneration: Boolean) {
        application.children(*COMPONENTS.toTypedArray())
            .filterNot { isProfileGeneration && it.isGuardedProfileReceiver() }
            .mapNotNull { it.android("name") }
            .filter { it in RemovedComponents }
            .forEach { add(Violation("removed", "$it must be removed: ${RemovedComponents.getValue(it)}")) }
    }

    private fun MutableList<Violation>.checkForegroundServices(application: Element) {
        val services = application.children("service")
        services.filter { it.android("foregroundServiceType") != null && it.android("name") != SENDER_SERVICE }
            .forEach { add(Violation("service", "service ${it.android("name")} declares a foreground service type")) }
        val sender = services.filter { it.android("name") == SENDER_SERVICE }
        if (sender.size > 1) add(Violation("service", "$SENDER_SERVICE is declared twice"))
        sender.forEach { service ->
            when {
                service.android("foregroundServiceType") != SENDER_SERVICE_TYPE ->
                    add(Violation("service", "$SENDER_SERVICE must have foregroundServiceType=$SENDER_SERVICE_TYPE"))
                service.children("intent-filter").isNotEmpty() ->
                    add(Violation("service", "$SENDER_SERVICE must not have an intent filter"))
                service.android("exported") != "false" ->
                    add(Violation("service", "$SENDER_SERVICE must set exported=\"false\""))
            }
        }
    }

    private fun MutableList<Violation>.checkPermissions(manifest: Element, applicationId: String) {
        val allowed = allowedPermissions(applicationId)
        manifest.children("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")
            .mapNotNull { it.android("name") }
            .filter { it !in allowed }
            .forEach { add(Violation("permissions", "permission $it is not in the allow-list")) }
    }

    private fun MutableList<Violation>.checkCrashlyticsOptIn(application: Element) {
        val values = application.children("meta-data").associate { it.android("name") to it.android("value") }
        FullRequiredMetaData.filter { (name, value) -> values[name] != value }.forEach { (name, value) ->
            add(Violation("crashlytics", "meta-data $name must be \"$value\", was ${values[name]}"))
        }
    }

    /**
     * Optional hardware the app must not require. The microphone (voice-search §3.7): RECORD_AUDIO would otherwise
     * imply a required microphone and filter out TVs whose microphone is in the remote.
     */
    private val OptionalFeatures = listOf(
        "android.software.leanback",
        "android.hardware.touchscreen",
        "android.hardware.microphone",
    )

    private fun MutableList<Violation>.checkFeatures(manifest: Element) {
        val features = manifest.children("uses-feature").associateBy { it.android("name") }
        for (feature in OptionalFeatures) {
            if (features[feature]?.android("required") != "false") {
                add(Violation("features", "uses-feature $feature with required=\"false\" is missing"))
            }
        }
    }

    private fun MutableList<Violation>.checkRelease(application: Element) {
        if (application.isNotFalse("debuggable")) add(Violation("release", "release is debuggable"))
        if (application.isNotFalse("testOnly")) add(Violation("release", "release is testOnly"))
    }

    private fun Element.isGuardedProfileReceiver(): Boolean = tagName == "receiver" &&
        android("name") == PROFILE_INSTALL_RECEIVER && android("permission") == PROFILE_RECEIVER_PERMISSION

    private fun Element.isLauncherActivity(): Boolean = tagName == "activity" && android("name") == LAUNCHER_ACTIVITY

    private fun Element.isExternalSearchActivity(): Boolean =
        tagName == "activity" && android("name") == EXTERNAL_SEARCH_ACTIVITY

    /**
     * Fails closed: exported unless `exported` is exactly `"false"`, or absent without an intent filter (aapt2 also
     * accepts `TRUE`/`True`/`@bool/…`, which must not slip through).
     */
    private fun Element.isExported(): Boolean = when (android("exported")) {
        null -> children("intent-filter").isNotEmpty()
        else -> isNotFalse("exported")
    }

    /** Present with any value other than exactly `"false"` (e.g. `true`, `TRUE`, `@bool/x`): treated as true. */
    private fun Element.isNotFalse(name: String): Boolean = android(name).let { it != null && it != "false" }

    private fun Element.android(name: String): String? =
        if (hasAttributeNS(ANDROID_NS, name)) getAttributeNS(ANDROID_NS, name) else null

    private fun Element.names(tag: String): List<String> = children(tag).mapNotNull { it.android("name") }

    private fun Element.children(vararg tags: String): List<Element> = childElements().filter { it.tagName in tags }

    private fun Element.childElements(): List<Element> {
        val nodes = childNodes
        return (0 until nodes.length).map(nodes::item)
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { it as Element }
    }
}

/** Namespace-aware DOM parser with external entities and DTDs disabled. */
internal fun parse(xml: String): Document {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
    return factory.newDocumentBuilder().parse(xml.byteInputStream())
}
