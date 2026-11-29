package tv.telvy.core.crash

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** What this build can do; settings-feature shows the toggle only for [RemoteOptIn] and [LocalLogs]. */
public enum class CrashReportingCapability {
    /** foss: nothing is reported or stored. */
    None,

    /** Android full with Firebase configured: Crashlytics after explicit consent. */
    RemoteOptIn,

    /** Android full built without google-services.json: Crashlytics is present but cannot run. */
    Unavailable,

    /** Desktop: local crash logs, never uploaded. */
    LocalLogs,
}

/** Consent hook for settings-feature. Bound in Koin by the app/flavor module (one instance). */
public interface CrashReporting {
    public val capability: CrashReportingCapability

    /** Current consent; emits the persisted value (default per crash-reporting §3.2) and every change. */
    public val enabled: Flow<Boolean>

    /** Persists consent and applies it immediately (AC-5, AC-6, AC-11). No-op for None/Unavailable. */
    public suspend fun setEnabled(enabled: Boolean)

    /** Desktop only (capability [CrashReportingCapability.LocalLogs]); null elsewhere. */
    public val localLogs: LocalCrashLogs?
}

/** Explicit non-fatal reporting for call sites that catch an unexpected exception. */
public interface CrashReporter {
    /** Sanitized (CrashSanitizer) before it leaves the process or reaches disk; dropped when consent is off. */
    public fun recordNonFatal(throwable: Throwable)

    /** Only allow-listed keys; the value is sanitized and must pass [CrashKey.accept], else it is dropped. */
    public fun setKey(key: CrashKey, value: String)
}

/** Local crash log access; members exist on Desktop only (crash-reporting §3.1 desktopMain). */
public expect interface LocalCrashLogs

/**
 * The only custom keys that may be attached to a report. No user, account, video or query data: every key has a
 * closed set of [allowedValues] mirroring the app enum it is taken from.
 */
public enum class CrashKey(public val wireName: String, public val allowedValues: Set<String>) {
    /** `tv.telvy.app.Distribution` name. */
    Distribution("distribution", setOf("Full", "Foss", "Desktop")),

    /** `tv.telvy.core.designsystem.adaptive.DeviceType` name. */
    DeviceType("device_type", setOf("Tv", "Phone", "Desktop")),

    /** `tv.telvy.core.navigation.TopLevelDestination` name. */
    TopLevelScreen("screen", setOf("Home", "Search", "Library", "Settings")),

    /** Player engine. */
    PlayerEngine("player_engine", setOf("media3", "mpv")),
    ;

    /**
     * Returns the sanitized [value] if it matches [VALUE_PATTERN] and is one of [allowedValues]; null otherwise
     * (the caller drops the key).
     */
    public fun accept(value: String): String? =
        sanitizeCrashText(value, homeDir = null).takeIf { VALUE_PATTERN.matches(it) && it in allowedValues }

    public companion object {
        public val VALUE_PATTERN: Regex = Regex("[A-Za-z0-9_.-]{1,32}")
    }
}

/** No-op [CrashReporting] for `foss` (and tests): capability None, never enabled. */
public object NoCrashReporting : CrashReporting {
    override val capability: CrashReportingCapability = CrashReportingCapability.None
    override val enabled: Flow<Boolean> = flowOf(false)
    override val localLogs: LocalCrashLogs? = null

    override suspend fun setEnabled(enabled: Boolean) {
        // Nothing to persist: this build cannot report crashes.
    }
}

/** No-op [CrashReporter] for `foss` (and tests). */
public object NoOpCrashReporter : CrashReporter {
    override fun recordNonFatal(throwable: Throwable) {
        // Dropped: this build cannot report crashes.
    }

    override fun setKey(key: CrashKey, value: String) {
        // Dropped: this build cannot report crashes.
    }
}
