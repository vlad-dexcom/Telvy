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
    )

    /**
     * Permissions allowed only for one applicationId (i.e. one flavor: `tv.telvy` = full, `tv.telvy.foss` = foss), in
     * addition to [AllowedPermissions]. Flavor-only permissions are added here, one entry with its justification.
     */
    val ApplicationIdPermissions: Map<String, Map<String, String>> = mapOf(
        FULL_APPLICATION_ID to mapOf(
            "android.permission.REQUEST_INSTALL_PACKAGES" to "self-update of the full flavor via PackageInstaller",
            "android.permission.ACCESS_NETWORK_STATE" to
                "Firebase datatransport checks connectivity before upload (crash-reporting §3.5)",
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

    const val NETWORK_SECURITY_CONFIG = "@xml/network_security_config"

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val ACTION_MAIN = "android.intent.action.MAIN"
    private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
    private const val CATEGORY_LEANBACK = "android.intent.category.LEANBACK_LAUNCHER"
    private val COMPONENTS = listOf("activity", "activity-alias", "service", "receiver", "provider")

    fun check(mergedManifestXml: String, applicationId: String, isRelease: Boolean): List<Violation> {
        val manifest = parse(mergedManifestXml).documentElement
        val application = manifest.children("application").singleOrNull()
            ?: return listOf(Violation("application", "expected exactly one <application>"))
        return buildList {
            checkApplicationId(manifest, applicationId)
            checkBackup(application)
            checkCleartext(application)
            checkLauncher(application)
            checkExported(application)
            checkProviders(application)
            checkRemoved(application)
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

    /** The launcher activity is the only allowed exception (checked by `launcher`); providers: `provider` rule. */
    private fun MutableList<Violation>.checkExported(application: Element) {
        application.children(*COMPONENTS.toTypedArray())
            .filter { it.tagName != "provider" && !it.isLauncherActivity() && it.isExported() }
            .forEach { add(Violation("exported", "${it.tagName} ${it.android("name")} is exported")) }
    }

    private fun MutableList<Violation>.checkProviders(application: Element) {
        for (provider in application.children("provider")) {
            val name = provider.android("name")
            if (provider.isExported()) add(Violation("provider", "provider $name is exported"))
            if (provider.isNotFalse("grantUriPermissions") && provider.android("exported") != "false") {
                add(Violation("provider", "provider $name grants URI permissions without exported=\"false\""))
            }
        }
    }

    private fun MutableList<Violation>.checkRemoved(application: Element) {
        application.children(*COMPONENTS.toTypedArray())
            .mapNotNull { it.android("name") }
            .filter { it in RemovedComponents }
            .forEach { add(Violation("removed", "$it must be removed: ${RemovedComponents.getValue(it)}")) }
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

    private fun Element.isLauncherActivity(): Boolean = tagName == "activity" && android("name") == LAUNCHER_ACTIVITY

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

    private fun Element.children(vararg tags: String): List<Element> {
        val nodes = childNodes
        return (0 until nodes.length).map(nodes::item)
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { it as Element }
            .filter { it.tagName in tags }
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
